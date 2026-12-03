package io.github.brealorg.subshell.media

import android.app.Application
import android.os.Looper
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.harness.releaseWithoutHanging
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.ui.SubshellState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * VIDEOREVIEW01 (review of the video internals, 2026-12-02): the media buttons have one
 * view of the shared player for its whole life, a media session exists only while it
 * offers the buttons, a feed that does not scroll starts at its first video, and a track
 * with one side unknown sorts by the side its title names.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VideoReview01Test {
    @get:Rule
    val composeRule = createComposeRule()

    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val coordinator = testVideoPlaybackCoordinator(application)
    private val media = VideoMedia(
        mediaId = "t3_video",
        sources = listOf(
            VideoMediaSource(
                uri = "https://v.redd.it/t3_video/DASH_720.mp4",
                kind = VideoMediaSourceKind.PROGRESSIVE,
                mimeType = "video/mp4",
            ),
        ),
    )
    private var opened = 0
    private var open = 0
    private val countingOpener: VideoMediaSessionOpener = { _, _ ->
        opened += 1
        open += 1
        AutoCloseable { open -= 1 }
    }

    @After
    fun releaseCoordinator() {
        coordinator.releaseWithoutHanging()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
        composeRule.waitForIdle()
    }

    @Test
    fun recreatedActivitiesDriveTheOneButtonPlayerOfTheSharedPlayer() {
        val state = SubshellState(initialInteractionSideConfigured = true)
        val activity = mutableIntStateOf(0)
        composeRule.setContent {
            key(activity.intValue) {
                VideoMediaSessionEffect(state = state, coordinator = coordinator, appLocked = false, openSession = countingOpener)
            }
        }
        idle()
        repeat(3) {
            activity.intValue += 1
            idle()
        }

        coordinator.attach(Any(), media, muted = false, transitionId = 1L, rank = 0, playWhenReady = true)
        coordinator.mediaButtonPlayer.refresh()
        idle()

        assertTrue(
            "the latest activity drives the coordinator's own button player",
            coordinator.mediaButtonPlayer.isCommandAvailable(Player.COMMAND_PLAY_PAUSE),
        )
    }

    @Test
    fun aSessionExistsOnlyWhileAVideoWithSoundTakesTheButtons() {
        val state = SubshellState(initialInteractionSideConfigured = true)
        composeRule.setContent {
            VideoMediaSessionEffect(state = state, coordinator = coordinator, appLocked = false, openSession = countingOpener)
        }
        coordinator.attach(Any(), media, muted = true, transitionId = 1L, rank = 0, playWhenReady = true)
        coordinator.mediaButtonPlayer.refresh()
        idle()
        assertEquals("a muted video opens no session", 0, opened)

        coordinator.setMuted(false)
        coordinator.mediaButtonPlayer.refresh()
        idle()
        assertEquals(1, open)

        coordinator.setMuted(true)
        coordinator.mediaButtonPlayer.refresh()
        idle()
        assertEquals("muted again: the session is gone", 0, open)
    }

    @Test
    fun aFeedThatDoesNotScrollStartsAtItsFirstVideo() {
        val decision = VideoVisibilityPolicy.selectViewportOwner(
            activeVideoId = null,
            manualVideoId = null,
            metricsByMediaId = mapOf(
                "top" to metrics(offset = -0.30f),
                "bottom" to metrics(offset = 0.30f, terminal = true),
            ),
            autoplayEnabled = true,
            viewport = FeedViewportState(motion = FeedViewportMotion.IDLE, atStart = true, atEnd = true),
            orderedVideoIds = listOf("top", "bottom"),
        )

        assertEquals("top", decision.activeVideoId)
        assertEquals("viewport_start_owner", decision.transitionReason)
    }

    @Test
    fun aTrackWithOneSideUnknownSortsByTheSideItsTitleNames() {
        val tall = Format.Builder().setHeight(1080).build()
        val hd = Format.Builder().setWidth(1280).setHeight(720).build()
        val sd = Format.Builder().setWidth(854).setHeight(480).build()

        assertTrue(videoTrackSortOrder(tall, 0) > videoTrackSortOrder(hd, 1))
        assertTrue(videoTrackSortOrder(hd, 1) > videoTrackSortOrder(sd, 2))
    }

    private fun metrics(offset: Float, terminal: Boolean = false) = VideoSurfaceMetrics(
        visibleFraction = 1f,
        visibleViewportFraction = 0.30f,
        centerDistanceFraction = kotlin.math.abs(offset),
        isTerminalItem = terminal,
        centerOffsetFraction = offset,
    )
}
