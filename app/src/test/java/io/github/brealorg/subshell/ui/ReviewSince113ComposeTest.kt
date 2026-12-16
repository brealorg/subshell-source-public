package io.github.brealorg.subshell.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.ui.components.MainScreenHeader
import io.github.brealorg.subshell.ui.screens.selectOnLongPress
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The review of everything since 1.0.13: the findings a reader sees. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class ReviewSince113ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    /** FEEDREVIEW01_A_FEED_WITHOUT_SORTS_STILL_HAS_ITS_MENU_V1 */
    @Test
    fun aCustomFeedsTitleOpensItsMenu() {
        var hide by mutableStateOf(false)
        composeRule.setContent {
            SubshellTheme {
                MainScreenHeader(
                    title = "Tech",
                    state = SubshellState(),
                    feedSort = null,
                    hideReadPosts = hide,
                    hasReadPosts = true,
                    onHideReadPostsChanged = { hide = it },
                )
            }
        }
        // FEEDREVIEW01_THE_FEED_MENU_ARROW_SITS_BESIDE_THE_TITLE_V1
        val titleBox = composeRule.onNodeWithText("Tech", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val arrowBox = composeRule.onNodeWithContentDescription("Feed options", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("arrow starts at ${arrowBox.left}, title ends at ${titleBox.right}", arrowBox.left >= titleBox.right)
        assertTrue("arrow at ${arrowBox.top}..${arrowBox.bottom}, title at ${titleBox.top}..${titleBox.bottom}", arrowBox.top < titleBox.bottom && arrowBox.bottom > titleBox.top)
        composeRule.onNodeWithContentDescription("Feed options").performClick()
        composeRule.onNodeWithText("Hide read posts").performClick()
        composeRule.waitForIdle()
        assertEquals(true, hide)
    }

    /** SAVEDREVIEW01_A_LONG_PRESS_SURVIVES_A_RECOMPOSITION_V1 */
    @Test
    fun aLongPressHeldWhileTheRowRecomposesStillSelects() {
        var selected = 0
        var tick by mutableIntStateOf(0)
        composeRule.setContent {
            SubshellTheme {
                // A new lambda each time the row recomposes, as the saved list passes it.
                val seen = tick
                Box(Modifier.size(200.dp).selectOnLongPress { selected += 1 + seen * 0 }) { Text("A saved row $seen") }
                LaunchedEffect(Unit) {
                    while (true) {
                        delay(100)
                        tick++
                    }
                }
            }
        }
        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("A saved row", substring = true).performTouchInput { down(center) }
        repeat(8) {
            composeRule.mainClock.advanceTimeBy(100)
        }
        composeRule.onNodeWithText("A saved row", substring = true).performTouchInput {
            advanceEventTime(800)
            up()
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertEquals(1, selected)
    }
}
