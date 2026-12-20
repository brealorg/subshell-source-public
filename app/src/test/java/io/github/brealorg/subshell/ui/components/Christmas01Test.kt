package io.github.brealorg.subshell.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import io.github.brealorg.subshell.R
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** CHRISTMAS01: the decorations follow the date, and the snow stops by itself. */
@RunWith(RobolectricTestRunner::class)
class Christmas01Test {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theDecorationsLastFromTheFirstToTheTwentySeventhOfDecember() {
        assertFalse(isChristmasTime(LocalDate.of(2026, 11, 30)))
        assertTrue(isChristmasTime(LocalDate.of(2026, 12, 1)))
        assertTrue(isChristmasTime(LocalDate.of(2026, 12, 27)))
        assertFalse(isChristmasTime(LocalDate.of(2026, 12, 28)))
        assertFalse(isChristmasTime(LocalDate.of(2027, 1, 1)))
        assertTrue("next year too", isChristmasTime(LocalDate.of(2027, 12, 24)))
    }

    @Test
    fun theMenuGreetsAndTheMarkWearsAHatOnlyAtChristmas() {
        val today = mutableStateOf(LocalDate.of(2026, 12, 27))
        var mark = 0
        composeRule.setContent {
            val date = today.value
            CompositionLocalProvider(LocalToday provides { date }) {
                mark = subshellMarkDrawable()
                Text(stringResource(drawerTaglineRes()))
            }
        }
        composeRule.onNodeWithText("Merry Christmas").assertExists()
        assertEquals(R.drawable.ic_subshell_in_app_christmas, mark)
        composeRule.runOnIdle { today.value = LocalDate.of(2026, 12, 28) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Your Reddit, your way").assertExists()
        assertEquals(R.drawable.ic_subshell_in_app, mark)
    }

    @Test
    fun theSnowGoesOnWhileItRefreshesAndEndsAfterwards() {
        assertTrue(snowflakesAt(1f, stoppedAt = null).isNotEmpty())
        assertTrue("a slow answer", snowflakesAt(30f, stoppedAt = null).size > 10)
        assertFalse(snowHasEnded(30f, stoppedAt = null))
        // An answer at once still gives a short snowfall.
        assertTrue(snowflakesAt(1.2f, stoppedAt = 0.1f).size > 10)
        assertFalse(snowHasEnded(1.2f, stoppedAt = 0.1f))
        // When it ends, nothing is left in the air.
        listOf(0.1f, 3f, 12.5f).forEach { stopped ->
            val end = generateSequence(stopped) { it + 0.05f }.first { snowHasEnded(it, stopped) }
            assertTrue("after $stopped: $end", end - stopped < 4f)
            assertEquals("after $stopped", emptyList<Snowflake>(), snowflakesAt(end, stopped))
        }
    }

    @Test
    fun noFlakeJumpsInOrOut() {
        var t = 0f
        while (t < 12f) {
            snowflakesAt(t, stoppedAt = 5f).forEach { flake ->
                assertTrue("alpha ${flake.alpha}", flake.alpha in 0f..1f)
                assertTrue("y ${flake.y}", flake.y in 0f..1f)
                if (flake.y < 0.01f || flake.y > 0.99f) assertTrue("visible at the edge", flake.alpha < 0.11f)
            }
            t += 0.03f
        }
    }
}
