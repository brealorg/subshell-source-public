package io.github.brealorg.subshell.data.diagnostics

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.communityposts.POST_MENTIONS_NOTIFICATION_CHANNEL_ID
import io.github.brealorg.subshell.inbox.readNotificationDiagnostics
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** DIAGAUDIT01_* (diagnostics review, 2026-12-01). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DiagAudit01Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val now = 1_800_000_000_000L
    private val day = 24L * 60L * 60L * 1000L

    // DIAGAUDIT01_A_REPORT_HOLDS_TWO_WEEKS_V1
    @Test
    fun aReportLeavesOutEventsOlderThanTwoWeeks() {
        val old = DiagnosticEvents.appSessionStarted(now - 15 * day)
        val recent = DiagnosticEvents.appSessionStarted(now - 2 * day)
        val report = buildDiagnosticReport(
            snapshot = DiagnosticSnapshot(events = listOf(old, recent)),
            environment = environment(),
            generatedAtEpochMs = now,
        )
        assertFalse(report.contains(formatUtcTimestamp(old.timestampEpochMs)))
        assertTrue(report.contains(formatUtcTimestamp(recent.timestampEpochMs)))
        assertTrue(report.contains("older_events_left_out=1"))
    }

    // DIAGAUDIT01_A_REPORT_FITS_A_GITHUB_ISSUE_V1
    @Test
    fun aFullBufferStillFitsAGitHubIssue() {
        val events = (0 until 1000).map { i ->
            DiagnosticEvents.appSessionStarted(now - day + i * 60_000L).copy(
                level = DiagnosticLevel.ERROR,
                action = "inbox_background_post_mentions",
                failure = DiagnosticFailureSnapshot(
                    httpStatusCode = 503,
                    retryable = true,
                    retryAfterMs = 60_000L,
                    transportKind = "timeout",
                    networkValidated = true,
                    networkMetered = false,
                    deviceIdle = false,
                ),
            )
        }
        val report = buildDiagnosticReport(
            snapshot = DiagnosticSnapshot(events = events),
            environment = environment(),
            generatedAtEpochMs = now,
        )
        assertTrue("${report.length}", report.length <= 65_536)
        // The newest is kept, the oldest is the one left out.
        assertTrue(report.contains(formatUtcTimestamp(events.last().timestampEpochMs)))
        assertFalse(report.contains(formatUtcTimestamp(events.first().timestampEpochMs)))
        assertFalse(report.contains("events_left_out_for_length=0"))
    }

    // DIAGAUDIT01_POST_MENTIONS_ARE_IN_THE_REPORT_V1
    @Test
    fun theReportNamesThePostMentionTypeAndChannel() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(POST_MENTIONS_NOTIFICATION_CHANNEL_ID, "Mentions", NotificationManager.IMPORTANCE_NONE),
        )
        val diagnostics = readNotificationDiagnostics(context)
        assertEquals(true, diagnostics.types["post_mentions"])
        assertTrue(diagnostics.channels.toString(), POST_MENTIONS_NOTIFICATION_CHANNEL_ID in diagnostics.channels)
    }

    // DIAGAUDIT01_A_SHARED_REPORT_STAYS_FOR_AN_HOUR_V1 + CLEAR_REMOVES_THE_STAGED_REPORTS
    @Test
    fun aJustSharedReportSurvivesTheNextAndClearRemovesBoth() {
        val first = stageDiagnosticReport(context, "first", generatedAtEpochMs = now)
        first.file.setLastModified(now)
        val second = stageDiagnosticReport(context, "second", generatedAtEpochMs = now + 60_000L)
        assertTrue(first.file.isFile)
        assertTrue(second.file.isFile)

        // One older than an hour goes.
        val third = stageDiagnosticReport(context, "third", generatedAtEpochMs = now + 2 * 60 * 60_000L)
        assertFalse(first.file.exists())
        assertTrue(third.file.isFile)

        clearStagedDiagnosticReports(context)
        val folder = File(context.cacheDir, "diagnostics_reports")
        assertEquals(0, folder.listFiles()?.size ?: 0)
    }

    private fun environment() = DiagnosticReportEnvironment(
        appVersionName = "1.0.10",
        appVersionCode = 269L,
        buildType = "release",
        debugSlot = "",
        androidApi = 36,
        androidRelease = "16",
        deviceManufacturer = "Google",
        deviceModel = "Pixel",
        screenWidthDp = 411,
        screenHeightDp = 891,
        smallestScreenWidthDp = 411,
    )
}
