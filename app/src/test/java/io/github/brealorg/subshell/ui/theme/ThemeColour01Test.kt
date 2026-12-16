package io.github.brealorg.subshell.ui.theme

import io.github.brealorg.subshell.colorutil.hct.Hct
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * THEMECOLOUR01_A_STYLE_KEEPS_THE_CHOSEN_HUE_V1 / THEMECOLOUR01_A_SWATCH_SHOWS_THE_COLOUR_YOU_GET_V1
 * (#325, reported on r/subshell: Expressive turned a picked colour light blue, and the other
 * styles looked as if the colour did nothing).
 */
class ThemeColour01Test {
    @Test
    fun everyStyleButMonochromeKeepsTheChosenHue() {
        val failures = mutableListOf<String>()
        ThemeColour.entries.forEach { colour ->
            val seedHue = Hct.fromInt(colour.seed.toInt()).hue
            ThemeStyle.entries.filter { it != ThemeStyle.MONOCHROME && it != ThemeStyle.NEUTRAL }.forEach { style ->
                listOf(false, true).forEach { dark ->
                    listOf(0.0, 0.5, 1.0).forEach { level ->
                        val primary = generatedColorScheme(colour.seed.toInt(), style, dark, level).primary
                        val diff = hueDistance(seedHue, Hct.fromInt(primary.toArgb()).hue)
                        if (diff > 15.0) failures += "$colour/$style/${if (dark) "dark" else "light"}/$level: hue moved ${"%.0f".format(diff)}°"
                    }
                }
            }
        }
        assertEquals(failures.take(20).joinToString("\n"), emptyList<String>(), failures)
    }

    @Test
    fun expressiveRedIsRedNotBlue() {
        listOf(false, true).forEach { dark ->
            val primary = generatedColorScheme(ThemeColour.RED.seed.toInt(), ThemeStyle.EXPRESSIVE, dark, 0.0).primary
            assertTrue("Expressive red (${if (dark) "dark" else "light"}) is red: $primary", primary.red > primary.blue && primary.red > primary.green)
        }
    }

    @Test
    fun aSwatchIsTheAccentItsColourGives() {
        ThemeStyle.entries.filter { it != ThemeStyle.MONOCHROME }.forEach { style ->
            ThemeContrast.entries.forEach { contrast ->
                listOf(false, true).forEach { dark ->
                    val chosen = ThemePalette(ThemeColour.GREEN, style, contrast)
                    val level = contrast.levelWith(0.0)
                    ThemeColour.entries.forEach { colour ->
                        assertEquals(
                            "$colour/$style/$contrast/dark=$dark",
                            basicColourScheme(chosen.copy(colour = colour), dark, level).primary,
                            swatchColour(chosen, colour, dark, level),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun subshellsSwatchIsTheHandMadeAccentAndMonochromeKeepsTheSeeds() {
        assertEquals(LightColors.primary, swatchColour(ThemePalette(), ThemeColour.SUBSHELL, dark = false, contrastLevel = 0.0))
        assertEquals(DarkColors.primary, swatchColour(ThemePalette(), ThemeColour.SUBSHELL, dark = true, contrastLevel = 0.0))
        val red = swatchColour(ThemePalette(style = ThemeStyle.TONAL_SPOT), ThemeColour.RED, dark = false, contrastLevel = 0.0)
        assertTrue("Tonal spot's red swatch is not the bright seed", red != Color(ThemeColour.RED.seed))
        ThemeColour.entries.forEach { colour ->
            assertEquals(Color(colour.seed), swatchColour(ThemePalette(style = ThemeStyle.MONOCHROME), colour, dark = true, contrastLevel = 0.0))
        }
    }

    private fun hueDistance(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }
}
