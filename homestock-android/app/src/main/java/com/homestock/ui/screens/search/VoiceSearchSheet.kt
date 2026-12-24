package com.homestock.ui.screens.search

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.homestock.voice.SpeechRecognizerManager
import kotlinx.coroutines.launch

/** Shown while nothing has been said yet. */
private val EXAMPLE_PHRASES = listOf(
    "« Où est le tournevis ? »",
    "« Je cherche les piles »",
    "« Le passeport »",
)

private enum class VoicePhase { IDLE, LISTENING, DONE }

/**
 * « Où est… ? » listening panel (bottom sheet). It starts listening as soon
 * as it opens (asking for the micro permission first if needed), pulses with
 * the voice level, shows the live transcription, and on the final text
 * closes itself then hands the text to [onResult]. Example phrases are shown
 * until something is heard, and again after an error (« Réessayer »).
 *
 * @param onPermissionDenied the micro permission was refused (the panel is
 *   closed; the caller points to the system settings).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalPermissionsApi::class)
@Composable
fun VoiceSearchSheet(
    language: String,
    onResult: (String) -> Unit,
    onDismiss: () -> Unit,
    onPermissionDenied: () -> Unit,
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val manager = remember { SpeechRecognizerManager(context) }
    var phase by remember { mutableStateOf(VoicePhase.IDLE) }
    var transcript by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var level by remember { mutableFloatStateOf(0f) }

    val currentLanguage by rememberUpdatedState(language)
    val currentOnResult by rememberUpdatedState(onResult)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnPermissionDenied by rememberUpdatedState(onPermissionDenied)

    /** Slides the sheet down, then [then] and the caller's onDismiss. */
    fun close(then: () -> Unit = {}) {
        manager.destroy()
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            then()
            currentOnDismiss()
        }
    }

    fun startListening() {
        error = null
        transcript = ""
        level = 0f
        phase = VoicePhase.LISTENING
        manager.startListening(
            language = currentLanguage,
            onResult = { text ->
                phase = VoicePhase.DONE
                transcript = text
                level = 0f
                close { currentOnResult(text) }
            },
            onError = { message ->
                phase = VoicePhase.IDLE
                error = message
                level = 0f
            },
            onPartial = { text -> if (phase == VoicePhase.LISTENING) transcript = text },
            // SpeechRecognizer reports roughly -2…10 dB.
            onRms = { rms -> level = ((rms + 2f) / 12f).coerceIn(0f, 1f) },
        )
    }

    val permission = rememberPermissionState(android.Manifest.permission.RECORD_AUDIO) { granted ->
        if (granted) startListening() else close { currentOnPermissionDenied() }
    }

    DisposableEffect(Unit) { onDispose { manager.destroy() } }

    // Listening right away: one tap on « Où est… ? » (or the launcher
    // shortcut) is enough to ask.
    LaunchedEffect(Unit) {
        if (permission.status.isGranted) startListening() else permission.launchPermissionRequest()
    }

    ModalBottomSheet(
        onDismissRequest = {
            manager.destroy()
            currentOnDismiss()
        },
        sheetState = sheetState,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Où est… ?",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            MicPulse(
                listening = phase == VoicePhase.LISTENING,
                level = level,
                onClick = {
                    when {
                        phase == VoicePhase.LISTENING -> manager.stop() // final text follows
                        phase == VoicePhase.DONE -> Unit
                        permission.status.isGranted -> startListening()
                        else -> permission.launchPermissionRequest()
                    }
                },
            )
            val status = when {
                error != null -> error.orEmpty()
                phase == VoicePhase.LISTENING && transcript.isBlank() -> "Je vous écoute…"
                phase == VoicePhase.LISTENING -> "Je vous écoute… touchez le micro quand c'est fini."
                phase == VoicePhase.DONE -> "Je cherche…"
                else -> "Touchez le micro pour parler."
            }
            Text(
                status,
                style = MaterialTheme.typography.bodyLarge,
                color = if (error != null) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            // Live transcription (not a live region: TalkBack reading it
            // aloud would be heard by the microphone).
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (transcript.isNotBlank()) {
                    Text(
                        transcript,
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                    )
                } else if (phase != VoicePhase.DONE) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            "Par exemple :",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        EXAMPLE_PHRASES.forEach { phrase ->
                            Text(
                                phrase,
                                style = MaterialTheme.typography.bodyLarge,
                                fontStyle = FontStyle.Italic,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = { close() }) { Text("Fermer") }
        }
    }
}

/**
 * The big micro button with a halo that breathes while listening and grows
 * with the voice level. Tapping it stops (or restarts) the listening.
 */
@Composable
private fun MicPulse(listening: Boolean, level: Float, onClick: () -> Unit) {
    val transition = rememberInfiniteTransition(label = "micPulse")
    val breathing by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.15f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breathing",
    )
    val voice by animateFloatAsState(
        targetValue = if (listening) level else 0f,
        label = "voiceLevel",
    )
    val haloScale = if (listening) breathing + voice * 0.35f else 1f
    val haloColor = MaterialTheme.colorScheme.primary.copy(alpha = if (listening) 0.20f else 0.08f)
    Box(Modifier.size(168.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(120.dp)
                .graphicsLayer {
                    scaleX = haloScale
                    scaleY = haloScale
                }
                .background(haloColor, CircleShape),
        )
        FilledIconButton(onClick = onClick, modifier = Modifier.size(88.dp)) {
            Icon(
                Icons.Filled.Mic,
                contentDescription = if (listening) "Arrêter l'écoute" else "Parler",
                modifier = Modifier.size(40.dp),
            )
        }
    }
}
