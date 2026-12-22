package io.github.brealorg.subshell.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SWIPECLOSE01 fixes from the review of 07f70b66..c3886e8e (2026-12-22). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SwipeDownToCloseReviewTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val closeState = SwipeDownToCloseState()
    private var closed = 0

    private fun show() {
        composeRule.setContent {
            Box(Modifier.fillMaxSize().swipeDownToClose(closeState, reduceMotion = false, onClose = { closed += 1 }))
        }
        composeRule.waitForIdle()
    }

    private fun touch(block: TouchInjectionScope.() -> Unit) {
        composeRule.onRoot().performTouchInput(block)
        composeRule.waitForIdle()
    }

    // SWIPECLOSE01_A_PINCH_DOES_NOT_DISABLE_THE_NEXT_SWIPE_V1
    @Test
    fun theFirstSwipeAfterAPinchCloses() {
        show()
        touch {
            down(0, center + Offset(-60f, 0f))
            down(1, center + Offset(60f, 0f))
            repeat(5) {
                moveBy(0, Offset(0f, 20f))
                moveBy(1, Offset(0f, 20f))
            }
            up(0)
            up(1)
        }
        assertEquals(0, closed)
        touch { swipe(center, center + Offset(0f, 200.dp.toPx()), 2_000) }
        assertEquals(1, closed)
    }

    // SWIPECLOSE01_A_NEW_DRAG_STOPS_THE_SPRING_BACK_V1
    @Test
    fun aDragDuringTheSpringBackIsNotPulledBack() {
        show()
        composeRule.mainClock.autoAdvance = false
        composeRule.onRoot().performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(0f, 5.dp.toPx()), 100) }
            advanceEventTime(400)
            up()
        }
        composeRule.mainClock.advanceTimeBy(32)
        // SWIPECLOSE02: the picture's place is its translation; the spring moves that.
        val grabbed = closeState.translation.y
        assertTrue("the spring has started from the release", grabbed > 0f)
        composeRule.onRoot().performTouchInput {
            down(center)
            repeat(8) { moveBy(Offset(0f, 5.dp.toPx()), 16) }
        }
        composeRule.mainClock.advanceTimeBy(1_000)
        val held = closeState.translation.y
        composeRule.onRoot().performTouchInput { up() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertTrue("the finger keeps the picture down: $held", held > 20f * composeRule.density.density)
    }

    @Test
    fun aSecondFingerDuringADragSpringsBackAndDoesNotClose() {
        show()
        touch {
            down(0, center)
            repeat(10) { moveBy(0, Offset(0f, 5.dp.toPx()), 50) }
        }
        assertTrue("dragged", closeState.offsetPx > 0f)
        touch { down(1, center + Offset(80f, 0f)) }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertEquals(0f, closeState.offsetPx, 0.5f)
        touch {
            up(1)
            moveBy(0, Offset(0f, 200.dp.toPx()), 100)
            up(0)
        }
        assertEquals("the touch that pinched does not close", 0, closed)
    }
}
