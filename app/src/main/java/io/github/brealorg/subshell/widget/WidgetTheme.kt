package io.github.brealorg.subshell.widget

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.glance.GlanceTheme
import androidx.glance.color.ColorProvider
import androidx.glance.color.ColorProviders
import androidx.glance.color.colorProviders
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.ui.SubshellSettings
import io.github.brealorg.subshell.ui.theme.ThemeMode
import io.github.brealorg.subshell.ui.theme.ThemePalette
import io.github.brealorg.subshell.ui.theme.basicColourScheme
import io.github.brealorg.subshell.ui.theme.levelWith
import io.github.brealorg.subshell.ui.theme.pureBlackColorScheme
import io.github.brealorg.subshell.ui.theme.systemContrastLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * WIDGETTHEME01_THE_WIDGETS_WEAR_THE_READERS_COLOURS_V1 (#326): the home-screen widgets wore
 * Glance's defaults (wallpaper colours on Android 12+, Glance's purple before), whatever the
 * reader picked on Settings › Appearance. They now wear what the app wears: the basic colour,
 * style and contrast when wallpaper colours are off, and light or dark as the reader chose
 * ("System" follows the home screen's own, as the app follows Android's).
 *
 * Null means Glance's own wallpaper colours, which Android keeps current by itself when the
 * wallpaper or night mode changes: used for wallpaper colours with System light/dark and no
 * Black. Every other choice is drawn from colours computed now and changes at the widgets' next
 * drawing (the app redraws them when it goes to the background).
 *
 * The roles follow Glance's own: the widget's background is the secondary container (Glance
 * uses the wallpaper's second accent), rows sit on the surface.
 */
internal fun widgetColours(context: Context, theme: SubshellSettings, systemContrastLevel: Double): ColorProviders? {
    val wallpaper = wallpaperSchemes(context, theme)
    if (wallpaper == null && theme.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return null
    val (light, dark) = wallpaper ?: run {
        val palette = ThemePalette(theme.themeColour, theme.themeStyle, theme.themeContrast)
        val level = theme.themeContrast.levelWith(systemContrastLevel)
        basicColourScheme(palette, dark = false, contrastLevel = level) to
            basicColourScheme(palette, dark = true, contrastLevel = level)
    }
    val day = WidgetRoles.of(light)
    val night = if (theme.pureBlackDarkTheme) WidgetRoles.pureBlack(dark) else WidgetRoles.of(dark)
    return when (theme.themeMode) {
        ThemeMode.SYSTEM -> providers(day, night)
        ThemeMode.LIGHT -> providers(day, day)
        ThemeMode.DARK -> providers(night, night)
    }
}

/**
 * Wallpaper colours read now, when Glance's own cannot show the choice (light or dark chosen
 * by the reader, or Black); null when wallpaper colours are off, not available, or Glance's
 * own suffice.
 */
private fun wallpaperSchemes(context: Context, theme: SubshellSettings): Pair<ColorScheme, ColorScheme>? {
    if (!theme.dynamicColor || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    if (theme.themeMode == ThemeMode.SYSTEM && !theme.pureBlackDarkTheme) return null
    return dynamicLightColorScheme(context) to dynamicDarkColorScheme(context)
}

/** The colours a widget draws with on one side of light/dark. */
internal class WidgetRoles(val scheme: ColorScheme, val widgetBackground: Color) {
    companion object {
        fun of(scheme: ColorScheme) = WidgetRoles(scheme, scheme.secondaryContainer)

        /**
         * Black, as the app's: the widget's background is black, and the rows keep a step
         * of grey above it so they still read as rows.
         */
        fun pureBlack(scheme: ColorScheme): WidgetRoles {
            val black = pureBlackColorScheme(scheme)
            return WidgetRoles(black.copy(surface = black.surfaceContainer), Color.Black)
        }
    }
}

private fun providers(day: WidgetRoles, night: WidgetRoles): ColorProviders {
    fun role(pick: ColorScheme.() -> Color) = ColorProvider(day = day.scheme.pick(), night = night.scheme.pick())
    return colorProviders(
        primary = role { primary },
        onPrimary = role { onPrimary },
        primaryContainer = role { primaryContainer },
        onPrimaryContainer = role { onPrimaryContainer },
        secondary = role { secondary },
        onSecondary = role { onSecondary },
        secondaryContainer = role { secondaryContainer },
        onSecondaryContainer = role { onSecondaryContainer },
        tertiary = role { tertiary },
        onTertiary = role { onTertiary },
        tertiaryContainer = role { tertiaryContainer },
        onTertiaryContainer = role { onTertiaryContainer },
        error = role { error },
        errorContainer = role { errorContainer },
        onError = role { onError },
        onErrorContainer = role { onErrorContainer },
        background = role { background },
        onBackground = role { onBackground },
        surface = role { surface },
        onSurface = role { onSurface },
        surfaceVariant = role { surfaceVariant },
        onSurfaceVariant = role { onSurfaceVariant },
        outline = role { outline },
        inverseOnSurface = role { inverseOnSurface },
        inverseSurface = role { inverseSurface },
        inversePrimary = role { inversePrimary },
        widgetBackground = ColorProvider(day = day.widgetBackground, night = night.widgetBackground),
    )
}

/** The reader's stored theme, read off the main thread, as colours for a widget. */
internal suspend fun storedWidgetColours(
    context: Context,
    preferences: () -> android.content.SharedPreferences = { SealedKeysPreferences.of(context.applicationContext) },
): ColorProviders? = withContext(Dispatchers.IO) {
    widgetColours(context, storedThemeSettings(preferences()), systemContrastLevel(context))
}

/** WIDGETTHEME01_THE_WIDGETS_WEAR_THE_READERS_COLOURS_V1 */
@Composable
internal fun SubshellWidgetTheme(colours: ColorProviders?, content: @Composable () -> Unit) {
    if (colours == null) GlanceTheme(content = content) else GlanceTheme(colors = colours, content = content)
}
