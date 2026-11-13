package com.github.mytv.dv.domain.settings

enum class ThemeMode { SYSTEM, LIGHT, DARK;
    fun isDarkTheme(systemIsDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemIsDark
        LIGHT -> false
        DARK -> true
    }
}
