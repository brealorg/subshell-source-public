package io.github.brealorg.subshell.ui.screens

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.model.MediaFormat
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.ViewerControlsHide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SWIPECLOSE01/02: a swipe down or up closes the picture viewers; paging, zoom and pinch keep their gestures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SwipeDownToCloseComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private var closed = 0
    private val state = SubshellState(initialViewerControlsHide = ViewerControlsHide.NEVER)
    private val image = SampleData.posts.first { it.kind == PostKind.IMAGE }
    private val gallery = SampleData.posts.first { it.gallery.size >= 2 }
        .let { post -> post.copy(gallery = post.gallery.map { it.copy(format = MediaFormat.IMAGE) }) }

    private fun show(post: Post) {
        composeRule.setContent { MediaViewerScreen(post = post, state = state, onBack = { closed += 1 }) }
        composeRule.waitForIdle()
    }

    private fun touch(block: TouchInjectionScope.() -> Unit) {
        composeRule.onRoot().performTouchInput(block)
        composeRule.waitForIdle()
    }

    private fun TouchInjectionScope.dragDown(distance: Float, millis: Long) =
        swipe(center, center + Offset(0f, distance), millis)

    private fun chromeShown(): Boolean =
        composeRule.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aSlowLongDragClosesAnImageOnce() {
        show(image)
        touch { dragDown(200.dp.toPx(), 2_000) }
        assertEquals(1, closed)
    }

    @Test
    fun aShortFlickClosesAGallery() {
        show(gallery)
        touch { dragDown(70.dp.toPx(), 60) }
        assertEquals(1, closed)
    }

    @Test
    fun aGifCloses() {
        show(SampleData.posts.first { it.kind == PostKind.GIF })
        touch { dragDown(200.dp.toPx(), 2_000) }
        assertEquals(1, closed)
    }

    @Test
    fun aCommentImageCloses() {
        composeRule.setContent {
            CommentMediaViewerScreen(uri = "https://i.redd.it/example.jpg", onBack = { closed += 1 })
        }
        touch { dragDown(200.dp.toPx(), 2_000) }
        assertEquals(1, closed)
    }

    @Test
    fun theControlsHideDuringTheDragAndAShortSlowDragSpringsBack() {
        show(image)
        touch {
            down(center)
            repeat(10) { moveBy(Offset(0f, 7.dp.toPx()), 100) }
        }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.waitForIdle()
        assertFalse(chromeShown())
        touch {
            advanceEventTime(500)
            up()
        }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertEquals(0, closed)
        assertTrue(chromeShown())
    }

    // SWIPECLOSE02 (owner 2026-12-22): a swipe up closes too; a sideways swipe still pages.
    @Test
    fun anUpwardSwipeClosesASidewaysSwipePages() {
        show(gallery)
        touch { swipeLeft() }
        assertEquals(0, closed)
        assertTrue(state.selectedMediaIndex >= 1)
        touch { swipeUp() }
        assertEquals(1, closed)
    }

    @Test
    fun aZoomedPictureTakesTheDragUntilItIsZoomedOut() {
        show(gallery)
        touch { doubleClick(center) }
        touch { dragDown(300.dp.toPx(), 200) }
        assertEquals(0, closed)
        touch { doubleClick(center) }
        touch { dragDown(300.dp.toPx(), 200) }
        assertEquals(1, closed)
    }

    @Test
    fun aPinchThatMovesDownDoesNotClose() {
        show(image)
        val far = 300f
        touch {
            pinch(
                start0 = center + Offset(-60f, 0f),
                end0 = center + Offset(-60f - far, far),
                start1 = center + Offset(60f, 0f),
                end1 = center + Offset(60f + far, far),
            )
        }
        assertEquals(0, closed)
    }

    @Test
    fun theReleaseIsDecidedByDistanceUnlessItIsFast() {
        assertTrue(verticalSwipeCloses(100f, 0f, 96f, 400f))
        assertFalse(verticalSwipeCloses(90f, 0f, 96f, 400f))
        assertTrue(verticalSwipeCloses(20f, 500f, 96f, 400f))
        assertFalse(verticalSwipeCloses(300f, -500f, 96f, 400f))
        assertFalse(verticalSwipeCloses(0f, 500f, 96f, 400f))
        // SWIPECLOSE02: the same rule upward.
        assertTrue(verticalSwipeCloses(-100f, 0f, 96f, 400f))
        assertFalse(verticalSwipeCloses(-90f, 0f, 96f, 400f))
        assertTrue(verticalSwipeCloses(-20f, -500f, 96f, 400f))
        assertFalse(verticalSwipeCloses(-300f, 500f, 96f, 400f))
    }
}
