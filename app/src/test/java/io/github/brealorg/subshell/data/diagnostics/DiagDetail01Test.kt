package io.github.brealorg.subshell.data.diagnostics

import android.app.Application
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.error.LocalFailureKind
import io.github.brealorg.subshell.inbox.readNotificationDiagnostics
import io.github.brealorg.subshell.media.media3FailureDetail
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * DIAGDETAIL01_* (diagnostic report review 2026-12-17): the private report said Media3's 1004
 * six times without what threw, made the reader work out each line's release from the update
 * lines, read "unknown" for a third of the slow frames, gave no failure rate, could not say
 * which Android beta, and called the retired Inbox channel "not created yet". Each now says
 * so, still without content.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@androidx.annotation.OptIn(UnstableApi::class)
class DiagDetail01Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val directory: File = Files.createTempDirectory("diag-detail-01").toFile()

    private fun store(versionCode: Long = 0L) =
        DiagnosticEventStore(directory = directory, maxEvents = 50, maxBytes = 64 * 1024, versionCode = versionCode)

    private val environment = DiagnosticReportEnvironment(
        appVersionName = "1.0.15",
        appVersionCode = 274,
        buildType = "release",
        debugSlot = "",
        androidApi = 37,
        androidRelease = "17",
        deviceManufacturer = "Google",
        deviceModel = "Pixel",
        screenWidthDp = 393,
        screenHeightDp = 874,
        smallestScreenWidthDp = 393,
    )

    private fun report(snapshot: DiagnosticSnapshot, mediaCounts: List<MediaOutcomeDay>? = null, now: Long = NOW) =
        buildDiagnosticReport(snapshot, environment, generatedAtEpochMs = now, mediaCounts = mediaCounts)

    @After
    fun tearDown() {
        MediaOutcomeCounts.installFile(null)
        directory.deleteRecursively()
    }

    // DIAGDETAIL01_EACH_EVENT_SAYS_ITS_VERSION_V1
    @Test
    fun eachEventSaysTheVersionThatWroteIt() {
        val snapshot = store(versionCode = 273).recordUserIncident(nowEpochMs = NOW - 1_000L)
        assertEquals(273L, snapshot.events.single().appVersionCode)
        assertTrue(report(snapshot).contains("version=273 level=warning subsystem=ui operation=user_incident_marked"))
    }

    // DIAGDETAIL01_A_FAILURE_SAYS_WHERE_IT_HAPPENED_V1
    @Test
    fun aMedia3RuntimeFailureSaysWhatThrewAndWhereWithoutTheAddress() {
        val thrown = IllegalStateException("surface released for https://v.redd.it/abc123xyz/DASH_720.mp4?sig=s3cr3t")
        val error = ExoPlaybackException.createForUnexpected(thrown, PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK)
        val detail = media3FailureDetail(error, "https://v.redd.it/abc123xyz/DASH_720.mp4?sig=s3cr3t")
        assertEquals("unexpected", detail?.mediaErrorType)
        assertEquals("v_redd_it", detail?.mediaHost)
        assertTrue(detail?.codeLocation.orEmpty(), detail?.codeLocation.orEmpty().startsWith("data.diagnostics.DiagDetail01Test."))

        val details = FailureDetails(retryable = true, localKind = LocalFailureKind.UNKNOWN)
            .withThrowableLocation(error)
            .let { it.copy(diagnosticDetail = detail) }
        assertEquals("IllegalStateException", details.exceptionClass)
        val snapshot = store(versionCode = 274).recordPresentedFailure(
            scopeKey = "media_video_playback",
            presentationKind = DiagnosticPresentationKind.DEGRADED,
            details = details,
            nowEpochMs = NOW - 1_000L,
        )
        val text = report(snapshot)
        listOf("exception=IllegalStateException", "at=data.diagnostics.DiagDetail01Test.", "media_error_type=unexpected", "media_host=v_redd_it")
            .forEach { assertTrue(it, text.contains(it)) }
        listOf("v.redd.it", "abc123xyz", "s3cr3t", "surface released").forEach { assertFalse(it, text.contains(it)) }
    }

    @Test
    fun aFailureWithoutACauseOrAStrangeValueKeepsWhatFits() {
        assertNull(FailureDiagnosticDetail.safe(codeLocation = "has space:1", mediaMime = "VIDEO/AVC; codecs", mediaHost = "evil.example"))
        assertEquals("video/avc", FailureDiagnosticDetail.safe(mediaMime = "video/avc")?.mediaMime)
        assertEquals("c2.exynos.hevc.decoder", FailureDiagnosticDetail.safe(mediaDecoder = "c2.exynos.hevc.decoder")?.mediaDecoder)
    }

    // DIAGDETAIL01_A_MEDIA_HOST_IS_A_KIND_NOT_AN_ADDRESS_V1
    @Test
    fun aMediaHostIsAKindNotAnAddress() {
        assertEquals("i_redd_it", diagnosticMediaHost("https://i.redd.it/fggmyrk3195i1.jpeg"))
        assertEquals("external_preview_redd_it", diagnosticMediaHost("https://external-preview.redd.it/x.jpeg?s=1"))
        assertEquals("redgifs", diagnosticMediaHost("https://media.redgifs.com/Clip.mp4"))
        assertEquals("other", diagnosticMediaHost("https://my-private-site.example/video.mp4"))
        assertNull(diagnosticMediaHost("not an address"))
    }

    // DIAGDETAIL01_EACH_EVENT_SAYS_ITS_VERSION_V1 + the appended fields: a line written before
    // (31 fields) reads with them empty, and every new field reads back.
    @Test
    fun theNewFieldsReadBackAndALineFromBeforeStillReads() {
        store(versionCode = 274).recordPresentedFailure(
            scopeKey = "media_video_playback",
            presentationKind = DiagnosticPresentationKind.DEGRADED,
            details = FailureDetails(
                retryable = true,
                exceptionClass = "IllegalStateException",
                diagnosticDetail = FailureDiagnosticDetail(
                    codeLocation = "androidx.media3.exoplayer.ExoPlayerImplInternal.handleMessage:123",
                    mediaErrorType = "renderer",
                    mediaDecoder = "c2.google.hevc.decoder",
                    mediaMime = "video/hevc",
                    mediaHost = "v_redd_it",
                ),
            ),
            nowEpochMs = 1_000L,
        )
        store(versionCode = 274).recordJankSummary(
            JankSummary(frames = 100, jankFrames = 2, worstFrameMs = 900L, worstScreen = "post", worstFrameScreen = "media", worstFrameAtStart = true),
            nowEpochMs = 2_000L,
        )
        val written = store().snapshot().events
        assertEquals(written, DiagnosticEventStore(directory = directory, maxEvents = 50, maxBytes = 64 * 1024).snapshot().events)
        assertEquals("c2.google.hevc.decoder", written.first().failure?.mediaDecoder)
        assertEquals("media", written.last().worstFrameScreen)
        assertEquals(true, written.last().worstFrameAtStart)

        // The owner's 1.0.14 report line (2026-12-17 18:24:48), as 1.0.14 wrote it: 31 fields.
        val log = File(directory, "events-v1.log")
        val header = log.readLines().first()
        val historical = listOf(
            "E", "9b3c3f0e-6f43-4d1e-9a37-2a4c1b9f0e11", "1766082288419", "WARNING", "MEDIA",
            "DEGRADED_ERROR_PRESENTED", "FAILED", "-", "-", "1", "-", "-", "-",
            "Playback error 1004".toByteArray().joinToString("") { "%02x".format(it) },
            "-", "0aecafa88177b9ab", "-", "media_video_playback",
        ) + List(13) { "-" }
        assertEquals(31, historical.size)
        log.writeText(header + "\n" + historical.joinToString("|") + "\n")
        val legacy = store().snapshot()
        assertEquals(0, legacy.invalidRecordCount)
        val event = legacy.events.single()
        assertEquals("Playback error 1004", event.failure?.mediaCode)
        assertNull(event.appVersionCode)
        assertNull(event.failure?.codeLocation)
        assertNull(event.worstFrameScreen)
    }

    // DIAGDETAIL01_THE_WORST_FRAME_SAYS_WHERE_V1
    @Test
    fun aSlowFrameWithoutAStateCountsAgainstTheLastScreenAndSaysItCameAtStart() {
        val tally = JankTally()
        repeat(98) { tally.add(8_000_000L, isJank = false, screen = null, fallbackScreen = "post") }
        tally.add(40_000_000L, isJank = true, screen = null, fallbackScreen = "post")
        tally.add(1_100_000_000L, isJank = true, screen = null, fallbackScreen = "media", atStart = true)
        val summary = tally.drain()!!
        assertEquals("post", summary.worstScreen)
        assertEquals("media", summary.worstFrameScreen)
        assertEquals(true, summary.worstFrameAtStart)
        val text = report(store().recordJankSummary(summary, nowEpochMs = NOW - 1_000L))
        assertTrue(text, text.contains("worst_frame_screen=media worst_frame_at_start=true"))
        assertFalse(text.contains("action=unknown"))
    }

    // DIAGDETAIL01_MEDIA_COUNTS_GIVE_THE_FAILURE_RATE_V1
    @Test
    fun mediaCountsGiveTheFailureRateForTheLastTwoWeeks() {
        MediaOutcomeCounts.installFile(File(directory, "media-counts-v1.txt"))
        val day = 24L * 60L * 60L * 1000L
        MediaOutcomeCounts.count(MediaOutcome.VIDEO_STARTED, NOW - 20 * day)
        MediaOutcomeCounts.flush(NOW - 20 * day)
        repeat(3) { MediaOutcomeCounts.count(MediaOutcome.VIDEO_STARTED, NOW) }
        MediaOutcomeCounts.count(MediaOutcome.VIDEO_FAILED, NOW)
        MediaOutcomeCounts.count(MediaOutcome.GIF_FAILED, NOW)
        val days = MediaOutcomeCounts.read(NOW)
        assertEquals(listOf(utcDay(NOW)), days.map { it.day })
        val text = report(DiagnosticSnapshot(), mediaCounts = days)
        assertTrue(
            text,
            text.contains("[media_counts]\n${utcDay(NOW)} video_started=3 video_failed=1 image_loaded=0 image_failed=0 gif_loaded=0 gif_failed=1"),
        )
        // Counted again later the same day adds to it.
        MediaOutcomeCounts.count(MediaOutcome.VIDEO_STARTED, NOW + 1_000L)
        assertEquals(4, MediaOutcomeCounts.read(NOW + 1_000L).single().videoStarted)
    }

    // DIAGDETAIL01_THE_ANDROID_BUILD_IS_NAMED_V1
    @Test
    fun theAndroidBuildAndPatchAreNamed() {
        val text = buildDiagnosticReport(
            DiagnosticSnapshot(),
            environment.copy(androidBuildId = "CP31.251205.007", androidSecurityPatch = "2026-12-05"),
            generatedAtEpochMs = NOW,
        )
        assertTrue(text.contains("android_build=CP31.251205.007\nsecurity_patch=2026-12-05"))
    }

    // DIAGDETAIL01_A_RETIRED_CHANNEL_READS_REMOVED_V1
    @Test
    fun theRetiredInboxChannelReadsRemoved() {
        val channels = readNotificationDiagnostics(context).channels
        assertEquals("removed", channels["subshell_inbox"])
        assertEquals("not_created_yet", channels["subshell_offline"])
    }

    private companion object {
        const val NOW = 1_766_082_346_866L
    }
}
