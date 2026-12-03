package io.github.brealorg.subshell

import io.github.brealorg.subshell.ui.SubshellSettings
import io.github.brealorg.subshell.ui.theme.SubshellThemeSettings
import io.github.brealorg.subshell.ui.theme.ThemeColour
import io.github.brealorg.subshell.ui.theme.ThemeContrast
import io.github.brealorg.subshell.ui.theme.ThemeMode
import io.github.brealorg.subshell.ui.theme.ThemePalette
import io.github.brealorg.subshell.ui.theme.ThemeStyle
import org.junit.Assert.assertEquals
import org.junit.Test

/** THEMEAUDIT01_THE_LOCK_SCREEN_WEARS_THE_READERS_THEME_V1 (theme review, 2026-12-01). */
class ThemeAudit01Test {
    private val readers = SubshellSettings(
        themeMode = ThemeMode.DARK,
        dynamicColor = false,
        pureBlackDarkTheme = true,
        themeColour = ThemeColour.BLUE,
        themeStyle = ThemeStyle.VIBRANT,
        themeContrast = ThemeContrast.HIGH,
    ).themeSettings()

    @Test
    fun theStoredThemeIsWornBeforeTheAppReportsIt() {
        val source = AppThemeSource()
        source.fromStorage(readers)

        assertEquals(ThemeMode.DARK, source.current.mode)
        assertEquals(true, source.current.pureBlack)
        assertEquals(false, source.current.dynamicColor)
        assertEquals(ThemePalette(ThemeColour.BLUE, ThemeStyle.VIBRANT, ThemeContrast.HIGH), source.current.palette)
    }

    @Test
    fun theAppsReportWinsAndALateStoredReadChangesNothing() {
        val source = AppThemeSource()
        val fromApp = SubshellThemeSettings(mode = ThemeMode.LIGHT)
        source.fromApp(fromApp)
        source.fromStorage(readers)

        assertEquals(fromApp, source.current)
    }
}
