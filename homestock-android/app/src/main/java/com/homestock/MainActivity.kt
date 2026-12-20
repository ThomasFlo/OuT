package com.homestock

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.homestock.ui.HomeStockRoot
import com.homestock.ui.theme.HomeStockTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    /** True while a "Où est… ?" shortcut launch is waiting to be handled by the UI. */
    private var voiceSearchRequested by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only on a fresh start: after a rotation the same intent is
        // redelivered and must not restart the microphone.
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            HomeStockTheme {
                HomeStockRoot(
                    voiceSearchRequested = voiceSearchRequested,
                    onVoiceSearchHandled = { voiceSearchRequested = false },
                )
            }
        }
    }

    // launchMode="singleTop": a shortcut tap while the app is already in front
    // lands here instead of creating a second activity.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == ACTION_VOICE_SEARCH) {
            voiceSearchRequested = true
        }
    }

    companion object {
        /** Action of the static "Où est… ?" shortcut (res/xml/shortcuts.xml). */
        const val ACTION_VOICE_SEARCH = "com.homestock.action.VOICE_SEARCH"
    }
}
