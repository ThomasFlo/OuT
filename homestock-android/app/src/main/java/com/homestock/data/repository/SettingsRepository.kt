package com.homestock.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.homestock.data.remote.NasAddress
import com.homestock.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "homestock_settings")

data class AppSettings(
    val nasHost: String = NasAddress.DEFAULT_HOST,
    val nasPort: Int = NasAddress.DEFAULT_PORT,
    val user1: String = "Utilisateur 1",
    val user2: String = "Utilisateur 2",
    val currentUser: String = "Utilisateur 1",
    val voiceLanguage: String = "fr-FR",
    val notificationsEnabled: Boolean = true,
    val setupCompleted: Boolean = false,
    val debugMode: Boolean = false,
    /** Emplacement of the last bottles added (pre-fills the photo import). */
    val lastWineEmplacementId: Long? = null,
    /** Paramètres > Apparence: follow the system (default), or force light / dark. */
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /** Material You: the phone's wallpaper colours (Android 12+). On by default. */
    val dynamicColor: Boolean = true,
    /**
     * The 3 intro screens were seen (or skipped). Only a first setup made
     * with this version sets it to false: people who already used the app
     * are not shown them (Réglages › « Revoir la présentation »).
     */
    val onboardingDone: Boolean = true,
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val HOST = stringPreferencesKey("nas_host")
        val PORT = intPreferencesKey("nas_port")
        val USER1 = stringPreferencesKey("user1")
        val USER2 = stringPreferencesKey("user2")
        val CURRENT = stringPreferencesKey("current_user")
        val LANG = stringPreferencesKey("voice_lang")
        val NOTIF = booleanPreferencesKey("notifications")
        val SETUP = booleanPreferencesKey("setup_completed")
        val DEBUG = booleanPreferencesKey("debug_mode")
        val LAST_WINE_EMPLACEMENT = longPreferencesKey("last_wine_emplacement")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")

        /** « Consultés récemment »: objet local ids, most recent first ("12,5,40"). */
        val RECENTLY_VIEWED = stringPreferencesKey("recently_viewed")

        /**
         * Emplacements used lately (objet saved or moved there), most recent
         * first ("7,3,12"): shown first by the « Où ? » picker.
         */
        val RECENT_EMPLACEMENTS = stringPreferencesKey("recent_emplacements")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { p ->
        AppSettings(
            nasHost = p[Keys.HOST] ?: NasAddress.DEFAULT_HOST,
            nasPort = p[Keys.PORT] ?: NasAddress.DEFAULT_PORT,
            user1 = p[Keys.USER1] ?: "Utilisateur 1",
            user2 = p[Keys.USER2] ?: "Utilisateur 2",
            currentUser = p[Keys.CURRENT] ?: (p[Keys.USER1] ?: "Utilisateur 1"),
            voiceLanguage = p[Keys.LANG] ?: "fr-FR",
            notificationsEnabled = p[Keys.NOTIF] ?: true,
            setupCompleted = p[Keys.SETUP] ?: false,
            debugMode = p[Keys.DEBUG] ?: false,
            lastWineEmplacementId = p[Keys.LAST_WINE_EMPLACEMENT],
            themeMode = ThemeMode.fromKey(p[Keys.THEME_MODE]),
            dynamicColor = p[Keys.DYNAMIC_COLOR] ?: true,
            onboardingDone = p[Keys.ONBOARDING_DONE] ?: true,
        )
    }

    /**
     * Objets opened recently (local ids, most recent first, at most
     * [MAX_RECENTLY_VIEWED]). Local ids are stable across syncs: a refresh
     * updates rows in place, and they are never reused.
     */
    val recentlyViewed: Flow<List<Long>> = context.dataStore.data
        .map { p -> parseIds(p[Keys.RECENTLY_VIEWED]) }
        .distinctUntilChanged()

    suspend fun addRecentlyViewed(localId: Long) = context.dataStore.edit {
        val ids = listOf(localId) + parseIds(it[Keys.RECENTLY_VIEWED]).filter { id -> id != localId }
        it[Keys.RECENTLY_VIEWED] = ids.take(MAX_RECENTLY_VIEWED).joinToString(",")
    }

    /**
     * Emplacements where objets were recently put (server ids, most recent
     * first, at most [MAX_RECENT_EMPLACEMENTS]). Ids that no longer exist are
     * simply skipped by the picker.
     */
    val recentEmplacements: Flow<List<Long>> = context.dataStore.data
        .map { p -> parseIds(p[Keys.RECENT_EMPLACEMENTS]) }
        .distinctUntilChanged()

    suspend fun addRecentEmplacement(emplacementId: Long) = context.dataStore.edit {
        val ids = listOf(emplacementId) +
            parseIds(it[Keys.RECENT_EMPLACEMENTS]).filter { id -> id != emplacementId }
        it[Keys.RECENT_EMPLACEMENTS] = ids.take(MAX_RECENT_EMPLACEMENTS).joinToString(",")
    }

    suspend fun setNas(host: String, port: Int) = context.dataStore.edit {
        it[Keys.HOST] = host
        it[Keys.PORT] = port
    }

    suspend fun setUsers(user1: String, user2: String) = context.dataStore.edit {
        it[Keys.USER1] = user1
        it[Keys.USER2] = user2
    }

    suspend fun setCurrentUser(name: String) = context.dataStore.edit {
        it[Keys.CURRENT] = name
    }

    suspend fun setVoiceLanguage(lang: String) = context.dataStore.edit {
        it[Keys.LANG] = lang
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) = context.dataStore.edit {
        it[Keys.NOTIF] = enabled
    }

    suspend fun setSetupCompleted(done: Boolean) = context.dataStore.edit {
        // A first setup is followed by the intro screens (once).
        if (done && it[Keys.SETUP] != true && it[Keys.ONBOARDING_DONE] == null) {
            it[Keys.ONBOARDING_DONE] = false
        }
        it[Keys.SETUP] = done
    }

    suspend fun setOnboardingDone(done: Boolean) = context.dataStore.edit {
        it[Keys.ONBOARDING_DONE] = done
    }

    suspend fun setDebugMode(enabled: Boolean) = context.dataStore.edit {
        it[Keys.DEBUG] = enabled
    }

    suspend fun setLastWineEmplacement(emplacementId: Long) = context.dataStore.edit {
        it[Keys.LAST_WINE_EMPLACEMENT] = emplacementId
    }

    suspend fun setThemeMode(mode: ThemeMode) = context.dataStore.edit {
        it[Keys.THEME_MODE] = mode.key
    }

    suspend fun setDynamicColor(enabled: Boolean) = context.dataStore.edit {
        it[Keys.DYNAMIC_COLOR] = enabled
    }

    private fun parseIds(raw: String?): List<Long> =
        raw?.split(',')?.mapNotNull { it.trim().toLongOrNull() }.orEmpty()

    companion object {
        const val MAX_RECENTLY_VIEWED = 8
        const val MAX_RECENT_EMPLACEMENTS = 5
    }
}
