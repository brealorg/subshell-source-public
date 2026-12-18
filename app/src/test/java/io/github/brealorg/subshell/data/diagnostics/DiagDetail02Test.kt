package io.github.brealorg.subshell.data.diagnostics

import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.error.FailureDetails
import java.io.File
import java.nio.file.Files
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DIAGDETAIL02_* (owner 2026-12-17): the detailed log is a choice, off by default, on for a day
 * or always; it keeps addresses, IDs, community names, exception texts and traces, never
 * secrets or message content; it is sealed, local, rolls, and goes with Clear and logout.
 */
class DiagDetail02Test {
    private val directory: File = Files.createTempDirectory("diag-detail-02").toFile()
    private var now = 1_766_082_346_866L

    /** A stand-in for the Keystore seal: marks and encodes, so a plain value is never on disk. */
    private class TestSeal(var unavailable: Boolean = false) : CachePayloadSeal {
        override val encrypts: Boolean = true
        override val currentPrefix: String = CachePayloadSeal.ENVELOPE_PREFIX
        override fun seal(plain: String, place: String): String =
            if (unavailable) CachePayloadSeal.UNAVAILABLE_PREFIX
            else CachePayloadSeal.ENVELOPE_PREFIX + Base64.getEncoder().encodeToString((place + "\u0000" + plain).toByteArray())
        override fun open(stored: String, place: String): String {
            val decoded = String(Base64.getDecoder().decode(stored.removePrefix(CachePayloadSeal.ENVELOPE_PREFIX)))
            check(decoded.startsWith(place + "\u0000"))
            return decoded.substringAfter('\u0000')
        }
    }

    private val seal = TestSeal()
    private val log = DetailedDiagnosticLog(directory, seal, now = { now })
    private val logFile get() = File(directory, "detailed-log-v1.log")

    private fun entry(kind: String = "video_error", url: String? = null, scope: String? = null, message: String? = null, trace: String? = null) =
        DetailedLogEntry(timestampEpochMs = now, versionCode = 274, kind = kind, scope = scope, url = url, message = message, trace = trace)

    @After
    fun tearDown() {
        DetailedDiagnostics.installForTest(null)
        directory.deleteRecursively()
    }

    // DIAGDETAIL02_A_DETAILED_LOG_IS_A_CHOICE_V1
    @Test
    fun offByDefaultNothingIsKept() {
        assertEquals(DetailedLogMode.OFF, log.state().mode)
        log.record(entry(url = "https://v.redd.it/abc"))
        assertFalse(logFile.exists())
        DetailedDiagnostics.installForTest(log)
        assertFalse(DetailedDiagnostics.isOn)
        DetailedDiagnostics.record(kind = "image_error", url = "https://i.redd.it/x.jpg")
        assertFalse(logFile.exists())
    }

    @Test
    fun aDayTurnsItselfOffAndTakesTheLogWithIt() {
        log.turnOnForADay()
        log.record(entry(url = "https://v.redd.it/abc"))
        assertEquals(1, log.entries().size)
        now += DetailedDiagnosticLog.DAY_MS - 1
        assertEquals(DetailedLogMode.DAY, log.state().mode)
        now += 2
        assertEquals(DetailedLogMode.OFF, log.state().mode)
        assertFalse(logFile.exists())
        assertTrue(log.entries().isEmpty())
    }

    // DIAGDETAIL02_THE_LOG_ROLLS_V1
    @Test
    fun alwaysOnKeepsTwoWeeks() {
        log.keepOn()
        log.record(entry(kind = "old"))
        now += DetailedDiagnosticLog.KEPT_MS + 1
        log.record(entry(kind = "new"))
        assertEquals(listOf("new"), log.entries().map { it.kind })
        assertEquals(DetailedLogMode.ALWAYS, log.state().mode)
    }

    @Test
    fun turningItOffDeletesItAndClearOrLogoutKeepTheChoice() {
        log.keepOn()
        log.record(entry())
        log.clearEntries()
        assertTrue(log.entries().isEmpty())
        assertEquals(DetailedLogMode.ALWAYS, log.state().mode)
        log.record(entry())
        log.turnOff()
        assertEquals(DetailedLogMode.OFF, log.state().mode)
        assertFalse(logFile.exists())
    }

    // DIAGDETAIL02_THE_LOG_IS_SEALED_AND_LOCAL_V1
    @Test
    fun eachEntryIsSealedAndOneThatCannotBeIsNotWritten() {
        log.keepOn()
        log.record(entry(url = "https://v.redd.it/abc123/DASH_720.mp4"))
        val lines = logFile.readLines()
        assertEquals(1, lines.size)
        assertTrue(lines.single().startsWith(CachePayloadSeal.ENVELOPE_PREFIX))
        assertFalse(lines.single().contains("v.redd.it"))
        seal.unavailable = true
        log.record(entry(url = "https://v.redd.it/second"))
        assertEquals(1, logFile.readLines().size)
        // A plain line put there by something else is not read.
        seal.unavailable = false
        logFile.appendText("D1\t1\t1\tplain\t\u0001\t\u0001\t\u0001\t\u0001\t\u0001\t\u0001\n")
        assertEquals(1, log.entries().size)
    }

    // DIAGDETAIL02_SECRETS_AND_WORDS_NEVER_GO_IN_V1
    @Test
    fun secretsJsonBodiesAndSearchTextNeverGoInWhileWhatHelpsStays() {
        log.keepOn()
        // Built from pieces, so the secret scan of the repository does not take them for real ones.
        val clientIdLike = listOf("aB3dE5", "fG7hJ9", "kL1mN3", "pQ5r").joinToString("")
        val jwt = listOf("eyJ" + "hbGciOiJIUzI1NiJ9", "eyJ" + "zdWIiOiJ0Ml9hYmMifQ", "c2lnbmF0dXJl").joinToString(".")
        val bearerValue = listOf("tok_", "ABCDEF", "1234567890xyz").joinToString("")
        log.record(
            entry(
                url = "https://v.redd.it/fggmyrk3195i1/HLSPlaylist.m3u8?a=1&s=SIGNATURE_VALUE#frag",
                scope = "search:my secret query",
                message = "HTTP 401 Bearer $bearerValue access_token=zzzTOPzzz client_id=$clientIdLike " +
                    "cookie: reddit_session=COOKIEVALUE $jwt Unexpected JSON token at offset 9: x JSON input: " +
                    "{\"body\":\"my private message text\"}",
                trace = "at io.github.brealorg.subshell.media.VideoPlayback\$listener.onPlayerError(VideoPlayback.kt:612)\n" +
                    "at androidx.media3.exoplayer.ExoPlayerImplInternal.handleMessage(ExoPlayerImplInternal.java:707)\n" +
                    "token=$clientIdLike",
            ),
        )
        log.record(entry(kind = "event viewport_error_presented", scope = "community-feed:r/AskNorway:hot"))
        // DIAGDETAIL02_THE_READER_IS_NEVER_NAMED_V1: Home's scope key as the Pixel 6 wrote it.
        log.record(
            entry(
                kind = "event viewport_error_presented",
                scope = "home-feed:account|authenticated|reddit:redreader_compatibility:k9x2qz|main|home|best",
                message = "owner t2_k9x2qz",
            ),
        )
        val text = renderDetailedLog(log.entries(), DiagnosticReportEnvironment("1.0.15", 274, "release", "", 37, "17", "Google", "Pixel", 1, 1, 1))
        listOf(
            "SIGNATURE_VALUE", "a=1", "frag", "my secret query", bearerValue, "zzzTOPzzz", clientIdLike,
            "COOKIEVALUE", jwt, "eyJ", "my private message text", "\"body\"", "k9x2qz",
        ).forEach { secret -> assertFalse("leaked: $secret\n$text", text.contains(secret)) }
        listOf(
            "https://v.redd.it/fggmyrk3195i1/HLSPlaylist.m3u8?…",
            "search:[search text left out]",
            "HTTP 401",
            "JSON input: [left out]",
            "VideoPlayback.kt:612",
            "androidx.media3.exoplayer.ExoPlayerImplInternal.handleMessage(ExoPlayerImplInternal.java:707)",
            "community-feed:r/AskNorway:hot",
            "home-feed:account|authenticated|reddit:redreader_compatibility:[account]|main|home|best",
            "owner t2_[account]",
        ).forEach { kept -> assertTrue("missing: $kept\n$text", text.contains(kept)) }
    }

    @Test
    fun theWarningCountsWhatTheLogHolds() {
        log.keepOn()
        log.record(entry(url = "https://v.redd.it/abc/DASH_720.mp4", scope = "reddit-post-vote:t3_1abcde", trace = "at x.y(Z.kt:1)"))
        log.record(entry(kind = "event", scope = "community-feed:r/AskNorway:hot", url = "https://www.reddit.com/r/norge/comments/1xyz99/title/"))
        assertEquals(
            DetailedLogSummary(entries = 2, addresses = 2, communities = 2, postIds = 2, traces = 1),
            detailedLogSummary(log.entries()),
        )
    }

    // Events reach the detailed log with their full scope key only while it is on; the private
    // event keeps only its fingerprint.
    @Test
    fun anEventGoesInWithItsScopeKeyOnlyWhileTheLogIsOn() {
        DetailedDiagnostics.installForTest(log)
        val events = DiagnosticEventStore(directory = File(directory, "events"), maxEvents = 50, maxBytes = 64 * 1024)
        events.recordViewportFailure("reddit-post-vote:t3_1abcde", FailureDetails(httpStatusCode = 500))
        assertTrue(log.entries().isEmpty())
        log.turnOnForADay()
        DetailedDiagnostics.refresh()
        val snapshot = events.recordViewportFailure("reddit-post-vote:t3_1abcde", FailureDetails(httpStatusCode = 500), nowEpochMs = now + 10_000L)
        assertEquals("reddit-post-vote:t3_1abcde", log.entries().single().scope)
        assertEquals("http=500", log.entries().single().detail)
        assertFalse(snapshot.events.joinToString().contains("t3_1abcde"))
    }

    // DIAGDETAIL01_THE_REPORT_SAYS_A_DETAILED_LOG_EXISTS_V1
    @Test
    fun thePrivateReportNamesTheModeNeverTheEntries() {
        log.keepOn()
        log.record(entry(url = "https://v.redd.it/abc123/DASH_720.mp4"))
        val text = buildDiagnosticReport(
            DiagnosticSnapshot(),
            DiagnosticReportEnvironment("1.0.15", 274, "release", "", 37, "17", "Google", "Pixel", 1, 1, 1),
            generatedAtEpochMs = now,
            detailedLog = log.status(),
        )
        assertTrue(text.contains("detailed_log=always\ndetailed_log_entries=1 (never in this report; shared separately)"))
        assertFalse(text.contains("v.redd.it"))
    }
}
