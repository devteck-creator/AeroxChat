package de.devteck.aeroxchat

import de.devteck.aeroxchat.util.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeSettingsTest {
    @Test
    fun defaultIsDarkSoTheLookStaysTheSame() {
        assertEquals(AppSettings.THEME_DARK, AppSettings.Values().themeMode)
        assertEquals(AppSettings.THEME_DARK, AppSettings.fromJson("{\"v\":1}").themeMode)
    }

    @Test
    fun modeSurvivesSaveAndLoad() {
        for (m in listOf(AppSettings.THEME_SYSTEM, AppSettings.THEME_LIGHT, AppSettings.THEME_DARK)) {
            val back = AppSettings.fromJson(AppSettings.toJson(AppSettings.Values(themeMode = m)))
            assertEquals(m, back.themeMode)
        }
    }

    @Test
    fun invalidModeFallsBackToDark() {
        assertEquals(AppSettings.THEME_DARK, AppSettings.fromJson("{\"themeMode\":7}").themeMode)
        assertEquals(AppSettings.THEME_DARK, AppSettings.fromJson("{\"themeMode\":-1}").themeMode)
    }

    @Test
    fun systemModeFollowsTheSystem() {
        assertTrue(AppSettings.isDark(AppSettings.THEME_SYSTEM, true))
        assertFalse(AppSettings.isDark(AppSettings.THEME_SYSTEM, false))
        assertFalse(AppSettings.isDark(AppSettings.THEME_LIGHT, true))
        assertTrue(AppSettings.isDark(AppSettings.THEME_DARK, false))
    }
}
