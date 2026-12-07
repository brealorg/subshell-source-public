package io.github.brealorg.subshell.data.diagnostics

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.inbox.readNotificationDiagnostics
import io.github.brealorg.subshell.media.reclaimedDecoderReloadsQuietly
import io.github.brealorg.subshell.media.videoPlaybackErrorCopy
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.error.videoPlaybackFailureDetails
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * DIAGNOISE01_* (owner's diagnostic report 2026-12-05): 85 of 144 lines were one slow
 * frame in thousands; a video stopped by Android taking its decoder back (Media3 4006)
 * said the device could not decode it and was not retryable; unused notification
 * channels read "missing"; Android 18 Beta 1 read as Android 17.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DiagNoise01Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun tally(frames: Int, slow: Int, slowMs: Long = 40L) = JankTally().apply {
        repeat(frames - slow) { add(durationNanos = 8_000_000L, isJank = false, screen = "home") }
        repeat(slow) { add(durationNanos = slowMs * 1_000_000L, isJank = true, screen = "home") }
    }

    // DIAGNOISE01_ONLY_JANK_A_READER_FEELS_IS_LOGGED_V1
    @Test
    fun aFewSlowFramesInThousandsAreNotLogged() {
        // From the report: 5 of 30 185 frames, the worst 139 ms.
        assertNull(tally(frames = 30_185, slow = 5, slowMs = 139L).drain())
        assertNull(tally(frames = 245, slow = 1, slowMs = 122L).drain())
    }

    @Test
    fun onePercentSlowOrAFrozenFrameIsLogged() {
        assertNotNull(tally(frames = 200, slow = 2).drain())
        val frozen = tally(frames = 30_000, slow = 1, slowMs = 700L).drain()
        assertEquals(700L, frozen?.worstFrameMs)
    }

    // DIAGNOISE01_A_RECLAIMED_DECODER_IS_TRIED_AGAIN_V1
    @Test
    fun aReclaimedDecoderIsReloadedOnceQuietly() {
        assertTrue(reclaimedDecoderReloadsQuietly(4006, reloadedBefore = false))
        assertFalse(reclaimedDecoderReloadsQuietly(4006, reloadedBefore = true))
        assertFalse(reclaimedDecoderReloadsQuietly(4003, reloadedBefore = false))
    }

    @Test
    fun aReclaimedDecoderIsRetryableAndSaysWhatHappened() {
        assertEquals(true, videoPlaybackFailureDetails(4006).retryable)
        assertEquals(false, videoPlaybackFailureDetails(4003).retryable)
        val copy = videoPlaybackErrorCopy(4006, null)
        assertEquals(UiText.Resource(R.string.video_err_title_media3_4006_decoder_reclaimed), copy.title)
        assertEquals(UiText.Resource(R.string.video_err_msg_android_took_the_video_decoder), copy.message)
    }

    // DIAGNOISE01_AN_UNUSED_CHANNEL_IS_NOT_MISSING_V1
    @Test
    fun aChannelNotMadeYetIsNotCalledMissing() {
        val channels = readNotificationDiagnostics(context).channels
        assertFalse(channels.containsValue("missing"))
        assertEquals("not_created_yet", channels["subshell_offline"])
    }

    // DIAGNOISE01_A_PREVIEW_ANDROID_SAYS_SO_V1
    @Test
    fun aPreviewAndroidIsNamedInTheReportAndTheIssue() {
        val preview = environment(codename = "DEV")
        val report = buildDiagnosticReport(DiagnosticSnapshot(events = emptyList()), preview)
        assertTrue(report.contains("android_release=17\nandroid_preview=DEV\n"))
        val url = URLDecoder.decode(
            buildPrefilledDiagnosticGitHubIssueUrl(DiagnosticGitHubRepository("brealorg", "subshell"), preview),
            "UTF-8",
        )
        assertTrue(url, url.contains("Android 17 preview DEV (API 37)"))

        val released = buildDiagnosticReport(DiagnosticSnapshot(events = emptyList()), environment(codename = "REL"))
        assertFalse(released.contains("android_preview"))
    }

    private fun environment(codename: String) = DiagnosticReportEnvironment(
        appVersionName = "1.0.11",
        appVersionCode = 270L,
        buildType = "release",
        debugSlot = "",
        androidApi = 37,
        androidRelease = "17",
        deviceManufacturer = "Google",
        deviceModel = "Pixel",
        screenWidthDp = 393,
        screenHeightDp = 874,
        smallestScreenWidthDp = 393,
        androidCodename = codename,
    )
}
