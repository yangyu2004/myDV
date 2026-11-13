package com.github.mytv.dv.domain.settings

import kotlin.test.*

class ThemeModeTest {
    @Test fun `system follows device while explicit modes override it`() {
        assertTrue(ThemeMode.SYSTEM.isDarkTheme(true)); assertFalse(ThemeMode.SYSTEM.isDarkTheme(false))
        assertTrue(ThemeMode.DARK.isDarkTheme(false)); assertFalse(ThemeMode.LIGHT.isDarkTheme(true))
    }
}
