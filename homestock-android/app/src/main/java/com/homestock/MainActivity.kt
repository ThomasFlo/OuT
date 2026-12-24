package com.homestock

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homestock.domain.model.ThemeMode
import com.homestock.ui.HomeStockRoot
import com.homestock.ui.MainViewModel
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
            // Activity-scoped: the same instance HomeStockRoot works with.
            val mainViewModel: MainViewModel = hiltViewModel()
            val settings by mainViewModel.settings.collectAsStateWithLifecycle()
            // Until DataStore answers (a few ms) the system setting applies;
            // HomeStockRoot shows nothing but the background meanwhile.
            HomeStockTheme(
                themeMode = settings?.themeMode ?: ThemeMode.SYSTEM,
                dynamicColor = settings?.dynamicColor ?: true,
            ) {
                HomeStockRoot(
                    voiceSearchRequested = voiceSearchRequested,
                    onVoiceSearchHandled = { voiceSearchRequested = false },
                    viewModel = mainViewModel,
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

        /**
         * android:shortcutId of that shortcut; the onboarding pins the same
         * id on the home screen (no duplicate).
         */
        const val SHORTCUT_VOICE_SEARCH_ID = "voice_search"
    }
}
