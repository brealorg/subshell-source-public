package io.github.brealorg.subshell.widget

import android.app.Application
import android.content.Context
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.color.ColorProviders
import androidx.glance.color.DayNightColorProvider
import androidx.glance.text.Text
import androidx.glance.unit.ColorProvider
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.ui.SubshellSettings
import io.github.brealorg.subshell.ui.theme.ThemeColour
import io.github.brealorg.subshell.ui.theme.ThemeContrast
import io.github.brealorg.subshell.ui.theme.ThemeMode
import io.github.brealorg.subshell.ui.theme.ThemePalette
import io.github.brealorg.subshell.ui.theme.ThemeStyle
import io.github.brealorg.subshell.ui.theme.basicColourScheme
import io.github.brealorg.subshell.ui.theme.pureBlackColorScheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** WIDGETTHEME01_THE_WIDGETS_WEAR_THE_READERS_COLOURS_V1 (#326) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WidgetTheme01Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private val redExpressive = SubshellSettings(
        dynamicColor = false,
        themeMode = ThemeMode.SYSTEM,
        themeColour = ThemeColour.RED,
        themeStyle = ThemeStyle.EXPRESSIVE,
        themeContrast = ThemeContrast.STANDARD,
    )
    private val palette = ThemePalette(ThemeColour.RED, ThemeStyle.EXPRESSIVE, ThemeContrast.STANDARD)
    private val light = basicColourScheme(palette, dark = false, contrastLevel = 0.0)
    private val dark = basicColourScheme(palette, dark = true, contrastLevel = 0.0)

    private fun ColorProvider.day() = (this as DayNightColorProvider).day
    private fun ColorProvider.night() = (this as DayNightColorProvider).night

    @Test
    fun aPickedColourIsTheWidgetsColourInLightAndDark() {
        val colours = present(widgetColours(context, redExpressive, systemContrastLevel = 0.0))
        assertEquals(light.primary, colours.primary.day())
        assertEquals(dark.primary, colours.primary.night())
        assertEquals(light.surface, colours.surface.day())
        assertEquals(dark.onSurface, colours.onSurface.night())
        assertEquals(light.secondaryContainer, colours.widgetBackground.day())
        assertEquals(dark.secondaryContainer, colours.widgetBackground.night())
    }

    @Test
    fun lightOrDarkChosenInTheAppIsWhatTheWidgetShows() {
        val darkOnly = present(widgetColours(context, redExpressive.copy(themeMode = ThemeMode.DARK), 0.0))
        assertEquals(dark.primary, darkOnly.primary.day())
        assertEquals(dark.primary, darkOnly.primary.night())
        val lightOnly = present(widgetColours(context, redExpressive.copy(themeMode = ThemeMode.LIGHT), 0.0))
        assertEquals(light.widgetBackgroundOf(), lightOnly.widgetBackground.night())
    }

    @Test
    fun blackGivesTheWidgetABlackBackgroundInDark() {
        val colours = present(widgetColours(context, redExpressive.copy(pureBlackDarkTheme = true), 0.0))
        assertEquals(Color.Black, colours.widgetBackground.night())
        assertEquals(light.secondaryContainer, colours.widgetBackground.day())
        assertEquals(pureBlackColorScheme(dark).surfaceContainer, colours.surface.night())
        assertEquals(light.surface, colours.surface.day())
    }

    @Test
    fun systemContrastIsReadFromAndroid() {
        val high = basicColourScheme(palette.copy(contrast = ThemeContrast.SYSTEM), dark = false, contrastLevel = 1.0)
        val colours = present(
            widgetColours(context, redExpressive.copy(themeContrast = ThemeContrast.SYSTEM), systemContrastLevel = 1.0),
        )
        assertEquals(high.primary, colours.primary.day())
    }

    @Test
    fun wallpaperColoursKeepGlancesOwnUnlessTheAppChoosesMore() {
        val wallpaper = redExpressive.copy(dynamicColor = true)
        assertNull("System light/dark: Glance's own, kept current by Android", widgetColours(context, wallpaper, 0.0))
        val darkOnly = present(widgetColours(context, wallpaper.copy(themeMode = ThemeMode.DARK), 0.0))
        assertEquals(dynamicDarkColorScheme(context).primary, darkOnly.primary.day())
        val black = present(widgetColours(context, wallpaper.copy(pureBlackDarkTheme = true), 0.0))
        assertEquals(Color.Black, black.widgetBackground.night())
    }

    @Test
    fun theStoredThemeReachesTheWidget() = runBlocking {
        val preferences = context.getSharedPreferences("widgettheme01", Context.MODE_PRIVATE)
        preferences.edit {
            putBoolean(SubshellSettings.DYNAMIC_COLOR, false)
            putString(SubshellSettings.THEME_COLOUR, ThemeColour.RED.name)
            putString(SubshellSettings.THEME_STYLE, ThemeStyle.EXPRESSIVE.name)
            putString(SubshellSettings.THEME_CONTRAST, ThemeContrast.STANDARD.name)
        }
        val colours = present(storedWidgetColours(context) { preferences })
        assertEquals(light.primary, colours.primary.day())
        assertEquals(dark.secondaryContainer, colours.widgetBackground.night())
    }

    @Test
    fun theWidgetIsDrawnInTheGivenColours() {
        val colours = present(widgetColours(context, redExpressive, 0.0))
        var drawnWith: ColorProviders? = null
        runGlanceAppWidgetUnitTest {
            setAppWidgetSize(DpSize(200.dp, 200.dp))
            setContext(context)
            provideComposable {
                SubshellWidgetTheme(colours) {
                    drawnWith = GlanceTheme.colors
                    Text("drawn")
                }
            }
            onNode(androidx.glance.testing.unit.hasText("drawn")).assertExists()
        }
        assertSame(colours, drawnWith)
    }

    private fun androidx.compose.material3.ColorScheme.widgetBackgroundOf() = secondaryContainer

    private fun <T : Any> present(value: T?): T {
        assertNotNull(value)
        return value!!
    }
}
