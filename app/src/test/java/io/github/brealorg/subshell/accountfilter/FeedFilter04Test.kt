package io.github.brealorg.subshell.accountfilter

import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.diagnostics.READ_EVENT_ACCOUNT_FACTS_FAILED
import io.github.brealorg.subshell.data.diagnostics.RedditReadDiagnostics
import io.github.brealorg.subshell.data.network.NetworkBearerTokenProvider
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.data.network.reddit.RedditCommentNetworkDataSource
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.ui.AccountFilter
import io.github.brealorg.subshell.ui.AuthorFacts
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** FEEDFILTER04_* (owner 2026-12-07, "ta alle issuene"): the account filter's loose ends. */
class FeedFilter04Test {
    private val nowSeconds = 1_796_000_000L
    private val young = AuthorFacts(commentKarma = 2, postKarma = 1, createdEpochSeconds = 1_500_000_000L)
    private val filter = AccountFilter(enabled = true, minCommentKarma = 100, minAccountAgeDays = 0, inComments = true)
    private val directory: File = Files.createTempDirectory("facts").toFile()
    private val events = CopyOnWriteArrayList<Pair<String, List<Pair<String, Any?>>>>()
    private val now: Executor = Executor { it.run() }

    @Before
    fun setUp() {
        AccountFilterFacts.clearForTest()
        AccountFilterFacts.nowMs = { nowSeconds * 1_000L }
        AccountFilterFacts.saveDelayMs = 0L
        RedditReadDiagnostics.installForTest { kind, fields -> events += kind to fields }
    }

    @After
    fun tearDown() {
        AccountFilterFacts.clearForTest()
        AccountFilterFacts.nowMs = System::currentTimeMillis
        AccountFilterFacts.saveDelayMs = 2_000L
        RedditReadDiagnostics.installForTest(null)
        directory.deleteRecursively()
    }

    // FEEDFILTER04_AUTHOR_FACTS_OUTLIVE_A_RESTART_V1
    @Test
    fun factsAreSealedOnTheDeviceAndReadBackAfterARestart() {
        val seal = FakeSeal()
        val file = File(directory, "facts")
        AccountFilterFacts.configure(filter, emptySet(), emptySet(), "me")
        AccountFilterFacts.installStore(AccountFactsStore(file, seal), now)
        AccountFilterFacts.record("newbie", young.copy(noVisibleComments = true))
        AccountFilterFacts.record("regular", young.copy(commentKarma = 5_000))
        assertTrue("sealed", file.readText().startsWith("e2:"))
        assertFalse("no name in the clear", "newbie" in file.readText())

        AccountFilterFacts.clearForTest() // a new process
        AccountFilterFacts.configure(filter, emptySet(), emptySet(), "me")
        AccountFilterFacts.installStore(AccountFactsStore(file, seal), now)
        assertEquals(young.copy(noVisibleComments = true), AccountFilterFacts.factsFor("newbie"))
        assertTrue(AccountFilterFacts.hidesComment(comment("newbie"), "r/elsewhere"))
        assertFalse(AccountFilterFacts.hidesComment(comment("regular"), "r/elsewhere"))
    }

    @Test
    fun aDayOldPlainOrDamagedFileGivesNothing() {
        val seal = FakeSeal()
        val file = File(directory, "facts")
        AccountFactsStore(file, seal).write(listOf(AccountFactsStore.Entry("old", young, nowSeconds * 1_000L - AccountFilterFacts.TTL_MS - 1)))
        assertTrue(AccountFactsStore(file, seal).read(nowSeconds * 1_000L, AccountFilterFacts.TTL_MS).isEmpty())
        file.writeText("newbie\t2\t1\t1500000000\t0\t\t${nowSeconds * 1_000L}")
        assertTrue("plain refused once sealing works", AccountFactsStore(file, seal).read(nowSeconds * 1_000L, AccountFilterFacts.TTL_MS).isEmpty())
        file.writeText("e2:not base64 at all")
        assertTrue(AccountFactsStore(file, seal).read(nowSeconds * 1_000L, AccountFilterFacts.TTL_MS).isEmpty())
    }

    // FEEDFILTER04_A_FAILED_AUTHOR_LOOKUP_IS_IN_THE_REPORT_V1
    @Test
    fun aFailedLookupIsReportedOnceInTenMinutes() = runBlocking {
        AccountFilterFacts.configure(filter, emptySet(), emptySet(), "me")
        val calls = Calls { 500 to "{}" }
        AccountFilterFacts.resolve(client(calls), listOf(ListingAuthor("a", "t2_a", null)))
        AccountFilterFacts.resolveCommentAuthors(client(calls), mapOf("b" to "t2_b"))
        assertEquals(1, events.size)
        assertEquals(READ_EVENT_ACCOUNT_FACTS_FAILED, events.single().first)
        assertEquals(listOf("surface" to "feed", "reason" to "http_500", "authors" to 1), events.single().second)
        AccountFilterFacts.nowMs = { nowSeconds * 1_000L + AccountFilterFacts.FAILURE_REPORT_INTERVAL_MS }
        AccountFilterFacts.resolveCommentAuthors(client(calls), mapOf("b" to "t2_b"))
        assertEquals("comments", events.last().second.first().second)
    }

    // FEEDFILTER04_A_SLOW_LOOKUP_NEVER_HOLDS_A_THREAD_LONGER_THAN_ITS_LIMIT_V1 (issue 7)
    @Test
    fun aHangingLookupLeavesTheThreadWithinItsLimit() = runBlocking {
        AccountFilterFacts.configure(filter, emptySet(), emptySet(), "me")
        val calls = Calls { request ->
            if (request.url.encodedPath.endsWith("user_data_by_account_ids")) Thread.sleep(6_000)
            200 to THREAD
        }
        val started = System.nanoTime()
        val page = RedditCommentNetworkDataSource(client(calls)).comments("t3_abc", RedditCommentSort.BEST)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(page is NetworkResult.Success)
        assertTrue("took $tookMs ms", tookMs < AccountFilterFacts.COMMENT_LOOKUP_TIMEOUT_MS + 1_000)
        assertEquals("timeout", events.single().second[1].second)
        assertFalse("unknown is shown", AccountFilterFacts.hidesComment(comment("newbie"), "r/elsewhere"))
    }

    // FEEDFILTER04_A_REPLY_TO_THE_READER_IS_NEVER_FOLDED_V1 and the admin from a thread
    @Test
    fun aReplyToTheReaderAndAnAdminAreNeverFolded() {
        AccountFilterFacts.configure(filter, emptySet(), emptySet(), "me")
        AccountFilterFacts.record("newbie", young)
        AccountFilterFacts.record("staff", young)
        assertTrue(AccountFilterFacts.hidesComment(comment("newbie"), "r/elsewhere", parentAuthor = "someone"))
        assertFalse(AccountFilterFacts.hidesComment(comment("newbie"), "r/elsewhere", parentAuthor = "Me"))
        AccountFilterFacts.noteAdmin("staff")
        assertFalse(AccountFilterFacts.hidesComment(comment("staff"), "r/elsewhere"))
    }

    @Test
    fun aThreadNamesItsAdmins() = runBlocking {
        AccountFilterFacts.configure(filter, emptySet(), emptySet(), "me")
        AccountFilterFacts.record("staff", young)
        val calls = Calls { 200 to THREAD.replace("\"author\":\"newbie\"", "\"author\":\"staff\",\"distinguished\":\"admin\"") }
        RedditCommentNetworkDataSource(client(calls)).comments("t3_abc", RedditCommentSort.BEST)
        assertFalse(AccountFilterFacts.hidesComment(comment("staff"), "r/elsewhere"))
    }

    private fun comment(author: String) = Comment(id = "t1_$author", author = author, age = "1h", body = "b", score = 1, depth = 0, accent = 0L)

    /** Seals as "e2:" + base64, opens only that. */
    private class FakeSeal : CachePayloadSeal {
        override val encrypts = true
        override val currentPrefix = "e2:"
        override fun seal(plain: String, place: String) = "e2:" + java.util.Base64.getEncoder().encodeToString((place + "|" + plain).toByteArray())
        override fun open(stored: String, place: String): String {
            val text = String(java.util.Base64.getDecoder().decode(stored.removePrefix("e2:")))
            require(text.startsWith("$place|"))
            return text.removePrefix("$place|")
        }
    }

    private fun client(factory: Call.Factory) = SubshellHttpClient(
        callFactory = factory,
        endpoint = NetworkEndpoint.https("https://oauth.reddit.com/"),
        json = SubshellNetworkJson.providerJson,
        userAgent = "subshell-test",
        bearerTokenProvider = NetworkBearerTokenProvider { "bearer" },
    )

    private class Calls(private val script: (Request) -> Pair<Int, String>) : Call.Factory {
        val requests = CopyOnWriteArrayList<Request>()
        private val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                requests += request
                val (code, body) = script(request)
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body(body.toResponseBody("application/json".toMediaType())).build()
            }
            .build()

        override fun newCall(request: Request): Call = client.newCall(request)
    }

    private companion object {
        const val THREAD = """[
            {"kind":"Listing","data":{"children":[{"kind":"t3","data":{"id":"abc","name":"t3_abc","title":"t","subreddit":"elsewhere"}}]}},
            {"kind":"Listing","data":{"children":[{"kind":"t1","data":{"id":"c1","name":"t1_c1","author":"newbie",
              "author_fullname":"t2_n","body":"hello","score":1,"depth":0,"created_utc":1796000000.0,"replies":""}}]}}
        ]"""
    }
}
