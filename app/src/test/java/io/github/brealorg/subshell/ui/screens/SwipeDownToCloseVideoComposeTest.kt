package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.releaseWithoutHanging
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.VideoPlaybackCoordinator
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.SubshellState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SWIPECLOSE01: a swipe down closes a full-screen video, unless another gesture of the video owns it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SwipeDownToCloseVideoComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var closed = 0

    private val video = SampleData.posts.first().copy(
        id = "t3_swipeclose01",
        kind = PostKind.VIDEO,
        localMediaUri = "content://media/picked/swipeclose01",
        localMediaMimeType = "video/mp4",
        remoteVideoUri = null,
        remoteVideoHlsUri = null,
        remoteVideoFallbackUri = null,
        mediaAsset = null,
        videoWidth = 720,
        videoHeight = 1280,
    )

    private fun show(state: SubshellState, released: Boolean = true): VideoPlaybackCoordinator {
        closed = 0
        ensureWorkManagerInitialized(context)
        val coordinator = testVideoPlaybackCoordinator(context).apply { if (released) release() }
        state.playVideo(video.id)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalVideoPlaybackCoordinator provides coordinator) {
                MediaViewerScreen(post = video, state = state, onBack = { closed += 1 })
            }
        }
        frames()
        return coordinator
    }

    private fun frames(count: Int = 30) {
        repeat(count) { composeRule.mainClock.advanceTimeByFrame() }
    }

    private fun touch(block: TouchInjectionScope.() -> Unit) {
        composeRule.onRoot().performTouchInput(block)
        frames()
    }

    /** From the left part of the picture, clear of the buttons in the middle. */
    private fun TouchInjectionScope.dragDown() {
        val start = Offset(width * 0.25f, height * 0.3f)
        swipe(start, start + Offset(0f, 200.dp.toPx()), 300)
    }

    @Test
    fun aSwipeDownClosesAVideo() {
        show(SubshellState())
        touch { dragDown() }
        assertEquals(1, closed)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun theBrightnessSwipeKeepsTheLandscapeVideoOpen() {
        show(SubshellState(initialLandscapeVideoGesturesEnabled = true, initialLandscapeBrightnessGestureEnabled = true))
        touch { dragDown() }
        assertEquals(0, closed)
    }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land")
    fun aLandscapeVideoWithoutThoseSwipesCloses() {
        show(SubshellState(initialLandscapeVideoGesturesEnabled = false))
        touch { dragDown() }
        assertEquals(1, closed)
    }

    @Test
    fun aZoomedVideoPansInstead() {
        show(SubshellState(initialVideoPinchToZoom = true))
        touch {
            pinch(
                start0 = center + Offset(-50f, 0f),
                end0 = center + Offset(-180f, 0f),
                start1 = center + Offset(50f, 0f),
                end1 = center + Offset(180f, 0f),
            )
        }
        touch { dragDown() }
        assertEquals(0, closed)
    }

    @Test
    fun aFingerThatDriftsWhileHoldingForDoubleSpeedDoesNotClose() {
        val coordinator = show(SubshellState(initialVideoHoldForDoubleSpeed = true), released = false)
        try {
            composeRule.onRoot().performTouchInput { down(Offset(width * 0.25f, height * 0.3f)) }
            composeRule.mainClock.advanceTimeBy(800)
            frames(4)
            assertTrue(coordinator.holdingDoubleSpeed)
            touch { repeat(10) { moveBy(Offset(0f, 20.dp.toPx())) } }
            touch { up() }
            assertEquals(0, closed)
        } finally {
            coordinator.releaseWithoutHanging()
        }
    }
}
