package io.github.brealorg.subshell.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.model.RemoteCommentMedia
import io.github.brealorg.subshell.model.RemoteCommentMediaKind
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.ViewerCloseAnimation
import io.github.brealorg.subshell.ui.ViewerMotionSpeed
import io.github.brealorg.subshell.ui.ViewerSwipeClose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SWIPECLOSE02: the picture floats free with the finger, a swipe up closes too, and it flies home. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SwipeToCloseFloatsTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private var closed = 0
    private val floating = SwipeDownToCloseState()

    private fun show() {
        composeRule.setContent {
            Box(Modifier.fillMaxSize().swipeDownToClose(floating, reduceMotion = false, onClose = { closed += 1 }))
        }
        composeRule.waitForIdle()
    }

    private fun touch(block: TouchInjectionScope.() -> Unit) {
        composeRule.onRoot().performTouchInput(block)
        composeRule.waitForIdle()
    }

    @Test
    fun afterAVerticalStartThePictureFollowsTheFingerSidewaysAndSpringsBackTogether() {
        show()
        touch {
            down(center)
            repeat(4) { moveBy(Offset(0f, 10.dp.toPx()), 50) }
            repeat(4) { moveBy(Offset(15.dp.toPx(), 0f), 50) }
        }
        assertTrue("down: ${floating.offsetPx}", floating.offsetPx > 0f)
        assertTrue("sideways: ${floating.offsetXPx}", floating.offsetXPx > 40.dp.value)
        touch {
            advanceEventTime(500)
            up()
        }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertEquals(0, closed)
        assertEquals(0f, floating.offsetPx)
        assertEquals(0f, floating.offsetXPx)
    }

    @Test
    fun aTouchThatStartsSidewaysDoesNotMoveThePicture() {
        show()
        touch {
            down(center)
            repeat(6) { moveBy(Offset(15.dp.toPx(), 0f), 50) }
        }
        assertEquals(0f, floating.offsetXPx)
        assertEquals(0f, floating.offsetPx)
        touch { up() }
        assertEquals(0, closed)
    }

    @Test
    fun aSlowLongSwipeUpCloses() {
        show()
        touch { swipe(center, center - Offset(0f, 200.dp.toPx()), 2_000) }
        assertEquals(1, closed)
    }

    @Test
    fun aFastReleaseBackTowardTheStartCancelsUpAsWellAsDown() {
        show()
        touch {
            down(center)
            repeat(10) { moveBy(Offset(0f, -15.dp.toPx()), 100) }
            repeat(4) { moveBy(Offset(0f, 15.dp.toPx()), 8) }
            up()
        }
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
        assertEquals(0, closed)
    }

    @Test
    fun aViewerOpeningFromAnotherScreenTakesThePictureBehindOnceAGalleryPageDoesNot() {
        val state = SubshellState()
        var taken = 0
        val keys = mutableListOf<String>()
        state.beforeViewerOpens = { key ->
            taken += 1
            keys += key
        }
        val gallery = SampleData.posts.first { it.gallery.size >= 2 }
        state.openMedia(gallery, 0)
        assertEquals(1, taken)
        state.openMedia(gallery, 1)
        assertEquals("paging inside the open viewer keeps the first picture", 1, taken)
        state.closeMedia()
        state.openCommentMedia("c1", RemoteCommentMedia(kind = RemoteCommentMediaKind.IMAGE, uri = "https://i.redd.it/example.jpg"))
        assertEquals(2, taken)
        val image = SampleData.posts.first { it.kind == PostKind.IMAGE }
        state.openMedia(image)
        assertEquals(3, taken)
        assertEquals(
            listOf(
                postViewerSourceKey(gallery.id),
                commentViewerSourceKey("https://i.redd.it/example.jpg"),
                postViewerSourceKey(image.id),
            ),
            keys,
        )
    }

    // SWIPECLOSE02_THE_PICTURE_FLIES_BACK_TO_ITS_PLACE_V1
    @Test
    fun theFlightEndsExactlyOnThePlaceCroppedAsThere() {
        val wide = viewerFlightTo(Rect(10f, 20f, 110f, 70f), 400f, 800f, contentAspect = 2f)!!
        assertEquals(0.25f, wide.scale, 0.0001f)
        assertEquals(Offset(-140f, -355f), wide.translation)
        assertEquals(Rect(10f, 20f, 110f, 70f), wide.clip)
        // A square picture in a wide place fills its width and is cropped top and bottom.
        val square = viewerFlightTo(Rect(0f, 0f, 100f, 50f), 400f, 800f, contentAspect = 1f)!!
        assertEquals(0.25f, square.scale, 0.0001f)
        // Unknown shape: the place's own.
        assertEquals(0.25f, viewerFlightTo(Rect(0f, 0f, 100f, 50f), 400f, 800f, null)!!.scale, 0.0001f)
        assertNull(viewerFlightTo(Rect(0f, 0f, 0f, 50f), 400f, 800f, null))
    }

    /** Robolectric makes no real bitmaps here; the flights only need to know a picture exists. */
    private object StillPicture : ImageBitmap {
        override val width = 4
        override val height = 4
        override val colorSpace = ColorSpaces.Srgb
        override val hasAlpha = false
        override val config = ImageBitmapConfig.Argb8888

        override fun prepareToDraw() = Unit

        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit
    }

    private fun backdropWithPlace(): ViewerBackdrop = ViewerBackdrop().apply {
        picture = StillPicture
        sourceInWindow = Rect(40f, 60f, 240f, 160f)
    }

    @Test
    fun aViewerOpenedFromAPlaceFliesOutOfItAndSettles() {
        val backdrop = backdropWithPlace()
        lateinit var opened: SwipeDownToCloseState
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalViewerBackdrop provides backdrop) {
                opened = rememberSwipeDownToCloseState()
                Box(Modifier.fillMaxSize().swipeDownToClose(opened, reduceMotion = false, onClose = { closed += 1 }))
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(
            "starts small, at its place: ${opened.scale} alpha=${opened.contentAlpha} scrim=${opened.scrim} w=${opened.widthPx}",
            opened.scale < 0.9f,
        )
        assertTrue("the black comes in", opened.scrim < 0.9f)
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(1f, opened.scale)
        assertEquals(Offset.Zero, opened.translation)
        assertNull(opened.clip)
        assertEquals(1f, opened.scrim)
    }

    @Test
    fun aSwipeThatClosesFliesBackBeforeTheViewerCloses() {
        val backdrop = backdropWithPlace()
        composeRule.setContent {
            CompositionLocalProvider(LocalViewerBackdrop provides backdrop) {
                Box(Modifier.fillMaxSize().swipeDownToClose(floating, reduceMotion = false, onClose = { closed += 1 }))
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.onRoot().performTouchInput { swipe(center, center + Offset(0f, 300.dp.toPx()), 400) }
        composeRule.mainClock.advanceTimeBy(100)
        assertEquals("still flying", 0, closed)
        assertTrue("on its way home: ${floating.clip}", floating.clip != null)
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(1, closed)
    }

    @Test
    fun backFliesHomeToo() {
        val backdrop = backdropWithPlace()
        lateinit var close: () -> Unit
        composeRule.setContent {
            CompositionLocalProvider(LocalViewerBackdrop provides backdrop) {
                close = rememberViewerClose(floating, reduceMotion = false, onClose = { closed += 1 })
                Box(Modifier.fillMaxSize().swipeDownToClose(floating, reduceMotion = false, onClose = { closed += 1 }))
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { close() }
        composeRule.mainClock.advanceTimeBy(100)
        assertEquals(0, closed)
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(1, closed)
    }

    @Test
    fun reduceMotionClosesAtOnceWithoutAFlight() {
        val backdrop = backdropWithPlace()
        lateinit var close: () -> Unit
        composeRule.setContent {
            CompositionLocalProvider(LocalViewerBackdrop provides backdrop) {
                close = rememberViewerClose(floating, reduceMotion = true, onClose = { closed += 1 })
            }
        }
        composeRule.runOnIdle { close() }
        composeRule.waitForIdle()
        assertEquals(1, closed)
        assertEquals(1f, floating.scale)
    }

    // SWIPECLOSE02_THE_VIEWER_MOTION_IS_THE_READERS_CHOICE_V1
    private fun showWith(prefs: ViewerMotionPrefs, backdrop: ViewerBackdrop? = backdropWithPlace()) {
        composeRule.setContent {
            CompositionLocalProvider(LocalViewerBackdrop provides backdrop, LocalViewerMotionPrefs provides prefs) {
                Box(Modifier.fillMaxSize().swipeDownToClose(floating, reduceMotion = false, onClose = { closed += 1 }))
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun swipeOffKeepsTheViewerOpen() {
        showWith(ViewerMotionPrefs(swipe = ViewerSwipeClose.OFF))
        touch { swipe(center, center + Offset(0f, 300.dp.toPx()), 300) }
        touch { swipe(center, center - Offset(0f, 300.dp.toPx()), 300) }
        assertEquals(0, closed)
    }

    @Test
    fun downOnlyIgnoresAnUpwardSwipeAndClosesOnADownwardOne() {
        showWith(ViewerMotionPrefs(swipe = ViewerSwipeClose.DOWN_ONLY))
        touch { swipe(center, center - Offset(0f, 300.dp.toPx()), 2_000) }
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
        assertEquals(0, closed)
        touch { swipe(center, center + Offset(0f, 300.dp.toPx()), 2_000) }
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
        assertEquals(1, closed)
    }

    @Test
    fun noAnimationClosesAtOnce() {
        showWith(ViewerMotionPrefs(animation = ViewerCloseAnimation.NONE))
        composeRule.mainClock.autoAdvance = false
        composeRule.onRoot().performTouchInput { swipe(center, center + Offset(0f, 300.dp.toPx()), 400) }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(1, closed)
    }

    @Test
    fun slideAwayDoesNotFlyToThePlace() {
        showWith(ViewerMotionPrefs(animation = ViewerCloseAnimation.SLIDE_AWAY))
        composeRule.mainClock.autoAdvance = false
        composeRule.onRoot().performTouchInput { swipe(center, center + Offset(0f, 300.dp.toPx()), 400) }
        composeRule.mainClock.advanceTimeBy(100)
        assertEquals(0, closed)
        assertNull("no crop toward the place", floating.clip)
        assertTrue("it fades", floating.contentAlpha < 1f)
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(1, closed)
    }

    @Test
    fun theSpeedScalesTheFlight() {
        assertEquals(630, ViewerMotionPrefs(speed = ViewerMotionSpeed.CALM).millis(ViewerFlightInMillis))
        assertEquals(450, ViewerMotionPrefs().millis(ViewerFlightInMillis))
        assertEquals(280, ViewerMotionPrefs(speed = ViewerMotionSpeed.FAST).millis(ViewerFlightOutMillis))
        showWith(ViewerMotionPrefs(speed = ViewerMotionSpeed.CALM))
        composeRule.mainClock.autoAdvance = false
        composeRule.onRoot().performTouchInput { swipe(center, center + Offset(0f, 300.dp.toPx()), 400) }
        composeRule.mainClock.advanceTimeBy(450)
        assertEquals("a calm flight is still on its way at the normal length", 0, closed)
        composeRule.mainClock.advanceTimeBy(1_000)
        assertEquals(1, closed)
    }

    // SWIPECLOSE02_A_DRAG_STOPS_THE_FLIGHT_IN_V1 (review 2026-12-22)
    @Test
    fun aDragDuringTheFlightInTakesThePicture() {
        val backdrop = backdropWithPlace()
        lateinit var opened: SwipeDownToCloseState
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalViewerBackdrop provides backdrop) {
                opened = rememberSwipeDownToCloseState()
                Box(Modifier.fillMaxSize().swipeDownToClose(opened, reduceMotion = false, onClose = { closed += 1 }))
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onRoot().performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(0f, 20.dp.toPx()), 16) }
        }
        composeRule.mainClock.advanceTimeBy(1_000)
        assertTrue("the finger holds it down: ${opened.translation}", opened.translation.y > 50f)
        assertTrue("shrunk by the drag, not grown back by the flight: ${opened.scale}", opened.scale < 1f)
        assertNull("no crop left from the flight", opened.clip)
        composeRule.onRoot().performTouchInput { up() }
        composeRule.mainClock.advanceTimeBy(1_000)
    }

    // SWIPECLOSE02_DOWN_ONLY_DOES_NOT_FOLLOW_UPWARD_V1 (review 2026-12-22)
    @Test
    fun downOnlyKeepsThePictureStillAboveTheStartSidewaysToo() {
        showWith(ViewerMotionPrefs(swipe = ViewerSwipeClose.DOWN_ONLY))
        touch {
            down(center)
            repeat(4) { moveBy(Offset(0f, -15.dp.toPx()), 50) }
            repeat(4) { moveBy(Offset(15.dp.toPx(), 0f), 50) }
        }
        assertEquals(0f, floating.offsetXPx)
        assertEquals(Offset.Zero, floating.translation)
        assertTrue("the chrome stays", !floating.moved)
        touch { up() }
    }
}
