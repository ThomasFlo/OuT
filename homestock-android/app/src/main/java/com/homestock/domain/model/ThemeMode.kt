package com.homestock.domain.model

/**
 * Light / dark choice from Paramètres > Apparence. [key] is what DataStore
 * stores ("theme_mode"); an unknown or missing value means [SYSTEM].
 */
enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "Système"),
    LIGHT("light", "Clair"),
    DARK("dark", "Sombre");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}
