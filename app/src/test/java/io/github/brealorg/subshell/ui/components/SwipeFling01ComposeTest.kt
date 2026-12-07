package io.github.brealorg.subshell.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.VoteColorPalette
import io.github.brealorg.subshell.ui.VoteControlMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SWIPEFLING01_ONLY_THE_DISTANCE_RUNS_AN_ACTION_V1 (owner 2026-12-02): a quick, short
 * sideways flick meant as a scroll ran a vote, because a release faster than 125 dp/s sent
 * the row to its action anchor however short the drag. Only the distance decides now.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SwipeFling01ComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var upvotes = 0
    private var downvotes = 0

    private fun show() {
        val upvote = voteSwipeActionVisual(
            direction = 1,
            label = UiText.Plain("Upvote"),
            palette = VoteColorPalette.RED_BLUE,
            mode = VoteControlMode.COMFORTABLE,
            enabled = true,
        )
        val downvote = voteSwipeActionVisual(
            direction = -1,
            label = UiText.Plain("Downvote"),
            palette = VoteColorPalette.RED_BLUE,
            mode = VoteControlMode.COMFORTABLE,
            enabled = true,
        )
        // Standard distance (80 dp), as the reader has it unless they chose otherwise.
        composeRule.setContent {
            SwipeActionSurface(
                enabled = true,
                leftAction = downvote,
                rightAction = upvote,
                onLeft = { downvotes += 1 },
                onRight = { upvotes += 1 },
                modifier = Modifier.width(360.dp).height(96.dp),
            ) { contentModifier ->
                Box(contentModifier.height(96.dp).background(Color.White).testTag("card"))
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun aQuickShortFlickRunsNothingEitherWay() {
        show()
        // 40 dp in 40 ms: about 1 000 dp/s, far over the fling speed, far short of 80 dp.
        composeRule.onNodeWithTag("card").performTouchInput {
            val start = 160.dp.toPx()
            swipeLeft(startX = start, endX = start - 40.dp.toPx(), durationMillis = 40L)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("card").performTouchInput {
            val start = 160.dp.toPx()
            swipeRight(startX = start, endX = start + 40.dp.toPx(), durationMillis = 40L)
        }
        composeRule.waitForIdle()
        assertEquals(0, downvotes)
        assertEquals(0, upvotes)
    }

    @Test
    fun aQuickSwipePastTheDistanceStillVotes() {
        show()
        composeRule.onNodeWithTag("card").performTouchInput {
            val start = 20.dp.toPx()
            swipeRight(startX = start, endX = start + 140.dp.toPx(), durationMillis = 80L)
        }
        composeRule.waitForIdle()
        assertEquals(1, upvotes)
        assertEquals(0, downvotes)
    }
}
