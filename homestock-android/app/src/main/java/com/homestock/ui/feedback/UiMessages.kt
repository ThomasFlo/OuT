package com.homestock.ui.feedback

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import com.homestock.ui.components.openAppSettings
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One snackbar of the app-level host (see [UiMessagesEffect]).
 *
 * Exactly one of [onAction] / [onDismiss] runs once the snackbar is gone:
 * [onAction] when the action button was tapped, [onDismiss] otherwise (time
 * out, ✕, replaced by a newer message, or the screen went away).
 */
class UiMessage(
    val text: String,
    /** « Annuler », « Paramètres »…; null = no action button. */
    val actionLabel: String? = null,
    /** How long it stays on screen (TalkBack users get Android's longer recommended time). */
    val durationMillis: Long = UiMessages.SHORT_MS,
    val withDismissAction: Boolean = false,
    /** The action opens this app's page in the Android settings (denied permission). */
    val opensAppSettings: Boolean = false,
    val onAction: () -> Unit = {},
    val onDismiss: () -> Unit = {},
    /** False once the message no longer applies (an undo window already closed): skipped. */
    val isActive: () -> Boolean = { true },
)

/**
 * App-wide user feedback: one event bus feeding the single SnackbarHost of
 * HomeStockRoot (replaces the old Toasts and per-screen snackbars).
 *
 * ViewModels get it injected (Hilt singleton); composables read
 * [LocalUiMessages]. Thread-safe: [show] may be called from any thread.
 */
@Singleton
class UiMessages @Inject constructor() {

    private val channel = Channel<UiMessage>(Channel.BUFFERED)

    /** Collected by [UiMessagesEffect] only (one collector). */
    val messages: Flow<UiMessage> = channel.receiveAsFlow()

    /** Plain message, ~4 s ([long]: ~10 s, for longer explanations). */
    fun show(text: String, long: Boolean = false) {
        show(UiMessage(text = text, durationMillis = if (long) LONG_MS else SHORT_MS))
    }

    fun show(message: UiMessage) {
        channel.trySend(message)
    }

    /** Message with one action button (« Réessayer », « Voir »…). */
    fun showWithAction(
        text: String,
        actionLabel: String,
        long: Boolean = false,
        onAction: () -> Unit,
    ) {
        show(
            UiMessage(
                text = text,
                actionLabel = actionLabel,
                durationMillis = if (long) LONG_MS else SHORT_MS,
                onAction = onAction,
            ),
        )
    }

    /**
     * [text] with a « Paramètres » action opening this app's system settings:
     * after a permanent refusal of a permission (camera, micro, notifications)
     * Android no longer shows the dialog, the settings page is the only way back.
     */
    fun showWithSettingsAction(text: String) {
        show(
            UiMessage(
                text = text,
                actionLabel = "Paramètres",
                durationMillis = LONG_MS,
                withDismissAction = true,
                opensAppSettings = true,
            ),
        )
    }

    companion object {
        const val SHORT_MS = 4_000L
        const val LONG_MS = 10_000L
    }
}

/**
 * The app's [UiMessages], provided by HomeStockRoot. The fallback instance
 * is only there so a composable used outside the root never crashes (its
 * messages are then simply not shown).
 */
val LocalUiMessages = staticCompositionLocalOf { UiMessages() }

/**
 * Shows every [UiMessages] event in [hostState], one at a time: a new message
 * replaces the one on screen (whose [UiMessage.onDismiss] then runs, e.g. an
 * undo window closes early), as Material recommends.
 */
@Composable
fun UiMessagesEffect(messages: UiMessages, hostState: SnackbarHostState) {
    val context = LocalContext.current
    val accessibilityManager = LocalAccessibilityManager.current
    LaunchedEffect(messages, hostState) {
        val effectJob = coroutineContext[Job]
        var current: Job? = null
        messages.messages.collect { message ->
            if (!message.isActive()) return@collect
            // Replace the message on screen (or still waiting for the host):
            // its finally below reports it as dismissed.
            current?.cancel()
            // UNDISPATCHED: the try block is entered at once, so even a job
            // cancelled right away still reports its outcome (an undo waits
            // for it).
            current = launch(start = CoroutineStart.UNDISPATCHED) {
                var actionPerformed = false
                try {
                    val shownFor = recommendedTimeout(message, accessibilityManager)
                    val result = withTimeoutOrNull(shownFor) {
                        hostState.showSnackbar(
                            message = message.text,
                            actionLabel = message.actionLabel,
                            withDismissAction = message.withDismissAction,
                            duration = SnackbarDuration.Indefinite,
                        )
                    }
                    actionPerformed = result == SnackbarResult.ActionPerformed
                } finally {
                    // Also on cancellation (activity destroyed): the outcome
                    // must always be reported, an undo waits for it.
                    val recreating = effectJob?.isActive == false &&
                        context.findActivity()?.isChangingConfigurations == true
                    when {
                        actionPerformed ->
                            if (message.opensAppSettings) openAppSettings(context) else message.onAction()
                        // Rotation / dark mode while « Annuler » is offered:
                        // the recreated activity shows it again.
                        recreating && message.actionLabel != null && message.isActive() ->
                            messages.show(message)
                        else -> message.onDismiss()
                    }
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun recommendedTimeout(message: UiMessage, manager: AccessibilityManager?): Long =
    manager?.calculateRecommendedTimeoutMillis(
        message.durationMillis,
        containsIcons = message.withDismissAction,
        containsText = true,
        containsControls = message.actionLabel != null,
    ) ?: message.durationMillis
