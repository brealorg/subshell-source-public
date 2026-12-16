package io.github.brealorg.subshell.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import io.github.brealorg.subshell.ui.theme.ThemeColour
import io.github.brealorg.subshell.ui.theme.ThemeMode
import io.github.brealorg.subshell.ui.theme.ThemePalette
import io.github.brealorg.subshell.ui.theme.ThemeStyle
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import io.github.brealorg.subshell.ui.theme.basicColourScheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** THEMECOLOUR01_A_SWATCH_SHOWS_THE_COLOUR_YOU_GET_V1 (#325): the drawn swatch, not only the function. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-w411dp-h891dp")
class ThemeColour01SwatchComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theRedSwatchIsDrawnInTheColourRedGivesWithTheStyle() {
        var palette by mutableStateOf(ThemePalette(ThemeColour.BLUE, ThemeStyle.TONAL_SPOT))
        composeRule.setContent {
            SubshellTheme(mode = ThemeMode.LIGHT, palette = palette) {
                ThemeColourSwatches(
                    wallpaperSupported = false,
                    wallpaperSelected = false,
                    palette = palette,
                    onWallpaper = {},
                    onColour = {},
                )
            }
        }
        listOf(ThemeStyle.TONAL_SPOT, ThemeStyle.EXPRESSIVE, ThemeStyle.VIBRANT).forEach { style ->
            palette = ThemePalette(ThemeColour.BLUE, style)
            composeRule.waitForIdle()
            val centre = composeRule.onNodeWithContentDescription("Red").captureToImage().centre()
            val expected = basicColourScheme(palette.copy(colour = ThemeColour.RED), dark = false, contrastLevel = 0.0).primary
            assertTrue("$style: red swatch $centre is the accent $expected", centre.near(expected))
            assertTrue("$style: red swatch $centre is not the seed", !centre.near(Color(ThemeColour.RED.seed)))
        }
    }

    private fun androidx.compose.ui.graphics.ImageBitmap.centre(): Color {
        val pixels = IntArray(1)
        readPixels(pixels, startX = width / 2, startY = height / 2, width = 1, height = 1)
        return Color(pixels[0])
    }

    private fun Color.near(other: Color): Boolean {
        val a = toArgb()
        val b = other.toArgb()
        return listOf(16, 8, 0).all { shift -> abs(((a shr shift) and 255) - ((b shr shift) and 255)) <= 3 }
    }
}
