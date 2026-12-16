package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.backup.SettingsBackupRepository
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import io.github.brealorg.subshell.ui.theme.ThemeStyle
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * THEMECOLOUR02_A_STYLE_SAYS_WHAT_IT_DOES_TO_THE_COLOUR_V1 (#325): the Style row and each
 * choice say what the style does with the chosen colour, read as one radio button each.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-w411dp-h891dp")
class ThemeColour02StyleDescriptionsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun eachStyleSaysWhatItDoesToTheColour() {
        ensureWorkManagerInitialized(context)
        val state = SubshellState(initialInteractionSideConfigured = true, initialDynamicColor = false)
        composeRule.setContent {
            SubshellTheme(palette = state.themePalette) {
                SettingsScreen(
                    state = state,
                    backupRepository = SettingsBackupRepository(context, "test"),
                    onBack = {},
                    initialDestinationName = SettingsDestination.APPEARANCE.name,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("How your colour is used"))
        composeRule.onAllNodesWithText("Style").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val expected = mapOf(
            "Tonal spot" to "A soft, calm version of your colour",
            "Neutral" to "Almost grey, with a hint of your colour",
            "Vibrant" to "Strong, close to the colour you pick",
            "Expressive" to "Your colour with a contrasting second colour",
            "Monochrome" to "Black, white and greys, no colour",
        )
        assertEquals(ThemeStyle.entries.size, expected.size)
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        expected.forEach { (style, line) ->
            val rows = composeRule.onAllNodes(radio and hasText(style) and hasText(line)).fetchSemanticsNodes()
            assertEquals("$style: one radio row with its line", 1, rows.size)
        }
    }
}
