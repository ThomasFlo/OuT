package com.homestock.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.isGranted
import com.google.accompanist.permissions.rememberPermissionState
import com.homestock.voice.SpeechRecognizerManager

/**
 * Microphone button: requests RECORD_AUDIO, runs the recognizer, and reports
 * the final transcript via [onResult]. [onListening] flips while capturing.
 *
 * [onPermissionDenied] fires when the user refuses the micro permission (the
 * button stays usable: the next tap asks again, or the caller can point the
 * user to the system settings after a permanent refusal).
 *
 * When [autoStart] becomes true (e.g. launched from the "Où est… ?" app
 * shortcut) the button starts listening by itself — asking for the
 * permission first if needed — then calls [onAutoStartConsumed].
 */
@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun MicButton(
    language: String,
    onResult: (String) -> Unit,
    modifier: Modifier = Modifier,
    onError: (String) -> Unit = {},
    onPermissionDenied: () -> Unit = { onError("Permission micro requise") },
    onListening: (Boolean) -> Unit = {},
    autoStart: Boolean = false,
    onAutoStartConsumed: () -> Unit = {},
) {
    val context = LocalContext.current
    val manager = remember { SpeechRecognizerManager(context) }
    var listening by remember { mutableStateOf(false) }

    val currentLanguage by rememberUpdatedState(language)
    val currentOnResult by rememberUpdatedState(onResult)
    val currentOnError by rememberUpdatedState(onError)
    val currentOnListening by rememberUpdatedState(onListening)
    val currentOnPermissionDenied by rememberUpdatedState(onPermissionDenied)

    fun startListening() {
        listening = true
        currentOnListening(true)
        manager.startListening(
            language = currentLanguage,
            onResult = {
                listening = false
                currentOnListening(false)
                currentOnResult(it)
            },
            onError = {
                listening = false
                currentOnListening(false)
                currentOnError(it)
            },
        )
    }

    val permission = rememberPermissionState(android.Manifest.permission.RECORD_AUDIO) { granted ->
        if (granted) {
            startListening()
        } else {
            // Reset so the next tap re-triggers the request instead of
            // leaving the button in a dead "listening" state.
            listening = false
            currentOnListening(false)
            currentOnPermissionDenied()
        }
    }

    DisposableEffect(Unit) { onDispose { manager.destroy() } }

    LaunchedEffect(autoStart) {
        if (autoStart) {
            onAutoStartConsumed()
            if (permission.status.isGranted) {
                if (!listening) startListening()
            } else {
                permission.launchPermissionRequest()
            }
        }
    }

    IconButton(
        modifier = modifier,
        onClick = {
            if (!permission.status.isGranted) {
                permission.launchPermissionRequest()
                return@IconButton
            }
            if (listening) {
                manager.stop()
                listening = false
                currentOnListening(false)
            } else {
                startListening()
            }
        },
    ) {
        Icon(
            Icons.Filled.Mic,
            contentDescription = if (listening) "Arrêter l'écoute" else "Recherche vocale",
            tint = if (listening) MaterialTheme.colorScheme.tertiary
            else MaterialTheme.colorScheme.primary,
        )
    }
}
