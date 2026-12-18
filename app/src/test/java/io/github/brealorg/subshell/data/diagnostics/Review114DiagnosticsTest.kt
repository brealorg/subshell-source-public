package io.github.brealorg.subshell.data.diagnostics

import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review of everything since 1.0.14 (2026-12-18), the detailed log:
 * REVIEW114_NO_USER_IS_NAMED_V1, REVIEW114_NO_COPY_OUTLIVES_THE_LOG_V1 and
 * REVIEW114_THE_LOG_ROLLS_WHILE_IT_IS_WRITTEN_V1.
 */
class Review114DiagnosticsTest {
    private val root: File = Files.createTempDirectory("review-114").toFile()
    private val directory = File(root, "diagnostics")
    private val staged = File(root, "diagnostics_reports")
    private var now = 1_766_082_346_866L
    private val log = DetailedDiagnosticLog(directory, CachePayloadSeal.Plain, now = { now }, stagedReports = staged)
    private val logFile get() = File(directory, "detailed-log-v1.log")

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun entry(scope: String? = null, url: String? = null) =
        DetailedLogEntry(timestampEpochMs = now, versionCode = 274, kind = "event viewport_error_presented", scope = scope, url = url)

    private fun stage(name: String): File {
        val folder = File(staged, "folder-$name").apply { mkdirs() }
        return File(folder, "$name-20261218-090000.txt").apply { writeText("log text") }
    }

    // REVIEW114_NO_USER_IS_NAMED_V1
    @Test
    fun theReadersOwnCustomFeedAndProfileDoNotNameThem() {
        log.keepOn()
        log.record(entry(scope = "custom-feed:reddit:native_production:abc123:/user/brealorg/m/testur"))
        log.record(entry(scope = "profile-posts:reddit:native_production:abc123:brealorg"))
        log.record(entry(scope = "profile-comments:reddit:native_production:abc123:brealorg"))
        log.record(entry(url = "https://www.reddit.com/u/brealorg/about.json?raw_json=1"))
        log.record(entry(scope = "community-feed:reddit:native_production:abc123:android:hot"))

        val kept = log.entries()
        val text = kept.joinToString("\n") { listOfNotNull(it.scope, it.url).joinToString(" ") }
        assertFalse(text, "brealorg" in text)
        assertEquals("custom-feed:reddit:native_production:[account]:/user/[user]/m/testur", kept[0].scope)
        assertEquals("profile-posts:reddit:native_production:[account]:[user]", kept[1].scope)
        assertEquals("https://www.reddit.com/u/[user]/about.json?…", kept[3].url)
        // What the warning promises stays: the community and the feed's own name.
        assertEquals("community-feed:reddit:native_production:[account]:android:hot", kept[4].scope)
    }

    @Test
    fun aUsernameWrittenAsUSlashIsLeftOutAndACommunityIsKept() {
        assertEquals("by u/[user] in r/android", DetailedLogScrubber.scrub("by u/someone_else in r/android"))
    }

    // REVIEW114_NO_COPY_OUTLIVES_THE_LOG_V1
    @Test
    fun turningTheLogOffTakesItsSharedCopyAndLeavesAPrivateReport() {
        log.keepOn()
        val copy = stage(DetailedDiagnosticLog.STAGED_NAME_PREFIX)
        val report = stage("subshell-diagnostic")

        log.turnOff()

        assertFalse(copy.exists())
        assertFalse("an emptied folder goes", copy.parentFile!!.exists())
        assertTrue(report.exists())
    }

    @Test
    fun aLogoutOrClearTakesTheSharedCopy() {
        log.keepOn()
        val copy = stage(DetailedDiagnosticLog.STAGED_NAME_PREFIX)
        log.clearEntries()
        assertFalse(copy.exists())
    }

    @Test
    fun aDayThatEndsTakesTheSharedCopy() {
        log.turnOnForADay()
        val copy = stage(DetailedDiagnosticLog.STAGED_NAME_PREFIX)
        now += DetailedDiagnosticLog.DAY_MS + 1
        assertEquals(DetailedLogMode.OFF, log.state().mode)
        assertFalse(copy.exists())
    }

    // REVIEW114_THE_LOG_ROLLS_WHILE_IT_IS_WRITTEN_V1
    @Test
    fun aQuietLogDropsWhatIsOlderThanFourteenDaysFromTheFile() {
        log.keepOn()
        log.record(entry(url = "https://v.redd.it/first"))
        now += DetailedDiagnosticLog.KEPT_MS + DetailedDiagnosticLog.DAY_MS
        log.record(entry(url = "https://v.redd.it/second"))

        val lines = logFile.readLines().filter(String::isNotBlank)
        assertEquals(1, lines.size)
        assertTrue(lines.single().contains("second"))
    }
}
