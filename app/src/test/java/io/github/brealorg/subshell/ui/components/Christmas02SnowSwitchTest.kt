package io.github.brealorg.subshell.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.ui.SubshellSettings
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** CHRISTMAS02_SNOW_HAS_A_SWITCH_V1 (owner 2026-12-22): the snow can be turned off; on by default, backed up. */
@RunWith(RobolectricTestRunner::class)
class Christmas02SnowSwitchTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun snowShown(enabled: Boolean): Boolean {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalToday provides { LocalDate.of(2026, 12, 22) },
                LocalChristmasSnow provides enabled,
            ) {
                Box(Modifier.fillMaxSize()) { ChristmasSnow(refreshing = true, topPadding = 0.dp) }
            }
        }
        composeRule.waitForIdle()
        return composeRule.onAllNodes(androidx.compose.ui.test.hasTestTag(CHRISTMAS_SNOW_TAG))
            .fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun aRefreshSnowsWhileTheSwitchIsOn() {
        assertTrue(snowShown(enabled = true))
    }

    @Test
    fun aRefreshDoesNotSnowWhenTheSwitchIsOff() {
        assertFalse(snowShown(enabled = false))
    }

    @Test
    fun theSwitchIsOnByDefaultAndTravelsInABackup() {
        assertTrue(SubshellSettings().christmasSnow)
        val off = SubshellSettings(christmasSnow = false)
        assertEquals("false", off.toStorageMap()[SubshellSettings.CHRISTMAS_SNOW])
        assertFalse(SubshellSettings.fromStorageMap(off.toStorageMap()).christmasSnow)
        val older = off.toStorageMap() - SubshellSettings.CHRISTMAS_SNOW
        assertTrue("an older backup gets the default", SubshellSettings.fromStorageMap(older).christmasSnow)
        assertFalse(SubshellSettings.CHRISTMAS_SNOW in SubshellSettings.includedStorageKeys(older))
    }
}
