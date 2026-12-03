package io.github.brealorg.subshell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.brealorg.subshell.ui.SubshellSettings
import io.github.brealorg.subshell.ui.theme.SubshellThemeSettings
import io.github.brealorg.subshell.ui.theme.ThemePalette

/**
 * THEMEAUDIT01_THE_LOCK_SCREEN_WEARS_THE_READERS_THEME_V1 (theme review, 2026-12-01): what
 * MainActivity draws outside SubshellApp (the app lock) wears. SubshellApp's own report wins;
 * before it arrives the stored choices are used, and a stored read that ends after the report
 * changes nothing.
 */
internal class AppThemeSource {
    private var reportedByApp = false
    var current by mutableStateOf(SubshellThemeSettings())
        private set

    fun fromStorage(settings: SubshellThemeSettings) {
        if (!reportedByApp) current = settings
    }

    fun fromApp(settings: SubshellThemeSettings) {
        reportedByApp = true
        current = settings
    }
}

internal fun SubshellSettings.themeSettings(): SubshellThemeSettings = SubshellThemeSettings(
    mode = themeMode,
    dynamicColor = dynamicColor,
    pureBlack = pureBlackDarkTheme,
    textScale = appTextScale.factor,
    uiScale = appUiScale.factor,
    palette = ThemePalette(themeColour, themeStyle, themeContrast),
)
