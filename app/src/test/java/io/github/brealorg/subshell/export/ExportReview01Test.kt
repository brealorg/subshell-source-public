package io.github.brealorg.subshell.export

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.WorkManager
import io.github.brealorg.subshell.data.auth.AuthAccountIdentity
import io.github.brealorg.subshell.data.auth.AuthProfileHistoryCapability
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.auth.OAuthClientMode
import io.github.brealorg.subshell.data.auth.OAuthProvider
import io.github.brealorg.subshell.data.auth.OAuthTokenSet
import io.github.brealorg.subshell.data.auth.StoredOAuthSession
import io.github.brealorg.subshell.data.auth.reddit.RedditDataExportAccess
import io.github.brealorg.subshell.data.auth.reddit.RedditDataExportReader
import io.github.brealorg.subshell.data.network.JsonGetRequest
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.NetworkRateLimit
import io.github.brealorg.subshell.data.network.NetworkResponseMetadata
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.LocalDate
import java.util.zip.ZipInputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * EXPORTREVIEW01 (review of the Reddit data export, 2026-12-02): each account exports
 * on its own, every request asks for a current token, an export ends within its time,
 * and an export that throws or is stopped leaves no progress notification behind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExportReview01Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val a = "reddit:review-a"
    private val b = "reddit:review-b"

    @After
    fun tearDown() {
        if (WorkManager.isInitialized()) {
            listOf(a, b).forEach { WorkManager.getInstance(context).cancelUniqueWork(RedditDataExportScheduler.workName(it)) }
        }
    }

    @Test
    fun anotherAccountsExportIsNotDroppedWhileOneWaits() {
        ensureWorkManagerInitialized(context)
        RedditDataExportScheduler.enqueue(context, a)
        RedditDataExportScheduler.enqueue(context, b)

        val workManager = WorkManager.getInstance(context)
        val forA = workManager.getWorkInfosForUniqueWork(RedditDataExportScheduler.workName(a)).get()
        val forB = workManager.getWorkInfosForUniqueWork(RedditDataExportScheduler.workName(b)).get()
        assertEquals(1, forA.size)
        assertEquals(1, forB.size)
        assertTrue("B's export is its own work, not A's kept one", forA.single().id != forB.single().id)
    }

    @Test
    fun everyRequestUsesTheTokenTheAccountHasNow() = runBlocking {
        val tokens = ArrayDeque(listOf("first-value", "first-value", "second-value"))
        val sent = mutableListOf<String?>()
        val capability = object : AuthProfileHistoryCapability {
            override suspend fun ensureAuthorized(accountStableId: String): AuthSessionResult =
                AuthSessionResult.Authenticated(session(tokens.removeFirstOrNull() ?: "second-value"))
        }
        val calls = OkHttpClient.Builder().addInterceptor { chain ->
            sent += chain.request().header("Authorization")
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"kind":"Listing","data":{"after":null,"children":[]}}""".toResponseBody("application/json".toMediaType()))
                .build()
        }.build()
        val reader = RedditDataExportReader(calls, NetworkEndpoint.https("https://oauth.reddit.com/"), "test-agent", capability)

        val access = reader.open(a) as RedditDataExportAccess.Granted
        val _ = access.fetch(JsonGetRequest(pathSegments = listOf("user", "me", "saved")))
        val _ = access.fetch(JsonGetRequest(pathSegments = listOf("user", "me", "upvoted")))

        assertEquals(2, sent.size)
        assertTrue(sent[0].toString(), sent[0]!!.endsWith("first-value"))
        assertTrue(sent[1].toString(), sent[1]!!.endsWith("second-value"))
    }

    @Test
    fun anExportOutOfTimeWritesWhatItReadAndSaysTheRestIsMissing() = runBlocking {
        var asked = 0
        val output = ByteArrayOutputStream()
        val run = runRedditDataExport(
            username = "me",
            grantedScopes = setOf("*"),
            fetch = { _ ->
                asked += 1
                NetworkResult.Success(Json.parseToJsonElement(page(after = "t3_next$asked", id = "p$asked")), META)
            },
            pause = {},
            output = output,
            exportedAtEpochSeconds = 1_700_000_000L,
            appVersion = "test",
            timeLeft = { asked < 2 },
        )

        assertEquals("no request after the time ran out", 2, asked)
        assertEquals(2, run.items)
        assertTrue(run.lists.all { it.stop == STOP_TIME })
        val files = unzip(output.toByteArray())
        assertEquals(2, Json.parseToJsonElement(files.getValue("saved.json")).jsonObject.getValue("items").jsonArray.size)
        assertTrue(files.getValue("README.txt").contains("stops after $REDDIT_EXPORT_TIME_LIMIT_MINUTES minutes"))
        val summary = Json.parseToJsonElement(files.getValue("summary.json")).jsonObject
        assertTrue(summary.toString(), summary.toString().contains("\"time\""))
    }

    @Test
    fun anExportThatThrowsEndsAsAStoppedExportWithItsNotification() = runBlocking {
        val notifier = Notifier()
        val staged = Files.createTempFile("export", ".zip").toFile()
        val data = job(notifier, staged) { throw IOException("No space left on device") }

        assertEquals(account(data), a)
        assertEquals(RedditExportFailure.STOPPED.key, data.getString("message"))
        assertEquals(listOf(RedditExportFailure.STOPPED), notifier.failures)
        assertFalse(staged.exists())
    }

    @Test
    fun aStoppedExportTakesItsProgressNotificationAway() = runBlocking {
        val notifier = Notifier()
        val staged = Files.createTempFile("export", ".zip").toFile()
        try {
            job(notifier, staged) { throw CancellationException("stopped by Android") }
            fail("the cancellation goes on")
        } catch (_: CancellationException) {
        }
        assertEquals(1, notifier.cancels)
        assertTrue(notifier.progressShown)
        assertFalse(staged.exists())
    }

    private suspend fun job(
        notifier: Notifier,
        staged: File,
        fetch: suspend (JsonGetRequest) -> NetworkResult<JsonElement>,
    ): Data = runRedditExportJob(
        account = a,
        username = "me",
        access = RedditDataExportAccess.Granted(setOf("*"), fetch),
        notifier = notifier,
        staged = staged,
        save = { _, name -> "Downloads/subshell/$name" },
        today = LocalDate.of(2026, 12, 2),
        timeLeft = { true },
        pause = {},
        setProgress = {},
    )

    private fun account(data: Data): String? = data.getString("account")

    private class Notifier : RedditExportNotifier {
        val failures = mutableListOf<RedditExportFailure>()
        var cancels = 0
        var progressShown = false
        override fun progress(done: Int, total: Int) {
            progressShown = true
        }
        override fun saved(location: String, run: RedditExportRun) = Unit
        override fun failed(reason: RedditExportFailure) {
            failures += reason
        }
        override fun cancel() {
            cancels += 1
        }
    }

    private fun session(accessToken: String) = StoredOAuthSession(
        provider = OAuthProvider.REDDIT,
        tokens = OAuthTokenSet(accessToken, "refresh", "bearer", "history read", Long.MAX_VALUE),
        identity = AuthAccountIdentity(providerAccountId = "t2me", username = "me"),
        clientMode = OAuthClientMode.REDREADER_COMPATIBILITY,
    )

    private fun page(after: String, id: String): String =
        "{\"kind\":\"Listing\",\"data\":{\"after\":\"$after\",\"children\":[{\"kind\":\"t3\",\"data\":{\"name\":\"t3_$id\"}}]}}"

    private fun unzip(bytes: ByteArray): Map<String, String> {
        val files = mutableMapOf<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                files[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return files
    }

    private companion object {
        val META = NetworkResponseMetadata(200, 0L, NetworkRateLimit(null, null, null), null)
    }
}
