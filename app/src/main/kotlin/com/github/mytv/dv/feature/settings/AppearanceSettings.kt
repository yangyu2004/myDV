package com.github.mytv.dv.feature.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.github.mytv.dv.domain.settings.ThemeMode

data class AppearanceSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val isDynamicColorEnabled: Boolean = false,
)

class AppearanceSettingsStore internal constructor(
    private val preferencesProvider: () -> SharedPreferences,
) {
    constructor(context: Context) : this(
        preferencesProvider = {
            val appContext = context.applicationContext ?: context
            appContext.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        },
    )

    private val preferences by lazy(preferencesProvider)

    fun read(): AppearanceSettings = runCatching {
        val prefs = preferences
        AppearanceSettings(
            themeMode = runCatching { prefs.getString("theme", ThemeMode.DARK.name) }.getOrNull()
                ?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } } ?: ThemeMode.DARK,
            isDynamicColorEnabled = runCatching { prefs.getBoolean("dynamicColor", false) }.getOrDefault(false),
        )
    }.getOrElse { AppearanceSettings() }

    fun save(settings: AppearanceSettings) {
        runCatching {
            preferences.edit {
                putString("theme", settings.themeMode.name)
                putBoolean("dynamicColor", settings.isDynamicColorEnabled)
            }
        }
    }
}
