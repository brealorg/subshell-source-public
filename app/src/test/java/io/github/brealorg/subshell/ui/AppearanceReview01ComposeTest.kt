package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollAction
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.backup.SettingsBackupRepository
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.ui.screens.SettingsDestination
import io.github.brealorg.subshell.ui.screens.SettingsScreen
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * APPEARANCEREVIEW01_CONTRAST_IS_GREYED_WITH_WALLPAPER_COLOURS_V1 (review of APPEARANCE01,
 * 2026-12-01): with wallpaper colours the Contrast row is not tappable (it looked tappable and
 * did nothing); with a basic colour it opens its dialog.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class AppearanceReview01ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private fun show(dynamicColor: Boolean): SubshellState {
        val context = ApplicationProvider.getApplicationContext<Application>()
        ensureWorkManagerInitialized(context)
        val state = SubshellState(initialInteractionSideConfigured = true)
        state.updateDynamicColor(dynamicColor)
        composeRule.setContent {
            SubshellTheme {
                SettingsScreen(
                    state = state,
                    backupRepository = SettingsBackupRepository(context, "test"),
                    onBack = {},
                    initialDestinationName = SettingsDestination.APPEARANCE.name,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNode(hasScrollAction()).performScrollToNode(hasText("Contrast") and hasClickAction())
        return state
    }

    @Test
    fun withWallpaperColoursTheContrastRowIsNotTappable() {
        show(dynamicColor = true)
        composeRule.onNode(hasText("Contrast") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun withABasicColourTheContrastRowOpensItsDialog() {
        show(dynamicColor = false)
        composeRule.onNode(hasText("Contrast") and hasClickAction()).assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(true, composeRule.onAllNodesWithText("Cancel").fetchSemanticsNodes().isNotEmpty())
    }
}
