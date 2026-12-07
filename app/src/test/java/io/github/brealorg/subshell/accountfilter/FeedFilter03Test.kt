package io.github.brealorg.subshell.accountfilter

import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.network.NetworkBearerTokenProvider
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.data.network.reddit.RedditCommentNetworkDataSource
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.ui.AccountFilter
import io.github.brealorg.subshell.ui.AuthorFacts
import java.util.concurrent.CopyOnWriteArrayList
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

/**
 * FEEDFILTER03_COMMENTS_OUTSIDE_THE_LIMITS_ARE_FOLDED_V1 (owner 2026-12-07): with "Also in
 * comment sections" on, comments from accounts outside the limits are folded in threads
 * outside the reader's communities; the page's authors are read before it is shown.
 */
class FeedFilter03Test {
    private val nowSeconds = 1_796_000_000L
    private val old = AuthorFacts(commentKarma = 5_000, postKarma = 1, createdEpochSeconds = 1_500_000_000L)
    private val inComments = AccountFilter(enabled = true, minCommentKarma = 100, minAccountAgeDays = 0, inComments = true)

    @Before
    fun setUp() {
        AccountFilterFacts.clearForTest()
        AccountFilterFacts.nowMs = { nowSeconds * 1_000L }
    }

    @After
    fun tearDown() {
        AccountFilterFacts.clearForTest()
        AccountFilterFacts.nowMs = System::currentTimeMillis
    }

    @Test
    fun theCommentSwitchIsStoredOffByDefaultAndAnOlderValueKeepsItOff() {
        assertFalse(AccountFilter().inComments)
        assertEquals(inComments, AccountFilter.decode(inComments.encode()))
        assertFalse(AccountFilter.decode("1;10;30;0;0").inComments)
        assertTrue(AccountFilter.decode("1;10;30;0;0").enabled)
    }

    @Test
    fun aCommentIsFoldedOnlyOutsideWhatTheReaderChose() {
        AccountFilterFacts.configure(inComments, joined = setOf("r/mine"), followed = setOf("friend"), ownName = "me")
        listOf("newbie", "friend", "me", "op", "mod").forEach { name ->
            AccountFilterFacts.record(name, old.copy(commentKarma = 2))
        }
        AccountFilterFacts.record("regular", old)
        assertTrue(AccountFilterFacts.hidesComment(comment("newbie"), "r/elsewhere"))
        assertFalse(AccountFilterFacts.hidesComment(comment("regular"), "r/elsewhere"))
        assertFalse("a joined community", AccountFilterFacts.hidesComment(comment("newbie"), "r/mine"))
        assertFalse("a followed person", AccountFilterFacts.hidesComment(comment("friend"), "r/elsewhere"))
        assertFalse("the reader", AccountFilterFacts.hidesComment(comment("me"), "r/elsewhere"))
        assertFalse("the post's author", AccountFilterFacts.hidesComment(comment("op").copy(isOp = true), "r/elsewhere"))
        assertFalse("a moderator", AccountFilterFacts.hidesComment(comment("mod").copy(isModerator = true), "r/elsewhere"))
        assertFalse("unknown is shown", AccountFilterFacts.hidesComment(comment("stranger"), "r/elsewhere"))
        assertFalse("[deleted]", AccountFilterFacts.hidesComment(comment("[deleted]"), "r/elsewhere"))
        // The switch is the reader's; posts alone stay the default.
        AccountFilterFacts.configure(inComments.copy(inComments = false), setOf("r/mine"), setOf("friend"), "me")
        assertFalse(AccountFilterFacts.hidesComment(comment("newbie"), "r/elsewhere"))
    }

    @Test
    fun aHiddenProfileIsNotCheckedInComments() {
        AccountFilterFacts.configure(inComments.copy(noVisibleComments = true), emptySet(), emptySet(), "me")
        AccountFilterFacts.record("quiet", old.copy(commentKarma = 500, noVisibleComments = true))
        assertFalse(AccountFilterFacts.hidesComment(comment("quiet"), "r/elsewhere"))
    }

    @Test
    fun aThreadPageIsFilteredBeforeItIsReturned() = runBlocking {
        AccountFilterFacts.configure(inComments, emptySet(), emptySet(), "me")
        val calls = Calls { request ->
            val path = request.url.pathSegments.joinToString("/")
            when {
                path.startsWith("comments/") -> 200 to thread()
                path == "api/user_data_by_account_ids" -> 200 to
                    """{"t2_n":{"name":"newbie","comment_karma":2,"link_karma":1,"created_utc":1795000000.0}}"""
                else -> 404 to "{}"
            }
        }
        val page = RedditCommentNetworkDataSource(client(calls)).comments("t3_abc", RedditCommentSort.BEST)
        assertTrue(page is NetworkResult.Success)
        assertEquals(1, calls.requests.count { it.url.encodedPath.endsWith("user_data_by_account_ids") })
        assertEquals("t2_n", calls.requests.last().url.queryParameter("ids"))
        val newbie = (page as NetworkResult.Success).value.comments.single()
        assertTrue("known when the page arrives", AccountFilterFacts.hidesComment(newbie, "r/elsewhere"))
    }

    @Test
    fun withTheCommentSwitchOffAThreadAsksNothingMore() = runBlocking {
        AccountFilterFacts.configure(inComments.copy(inComments = false), emptySet(), emptySet(), "me")
        val calls = Calls { 200 to thread() }
        RedditCommentNetworkDataSource(client(calls)).comments("t3_abc", RedditCommentSort.BEST)
        assertEquals(1, calls.requests.size)
    }

    private fun comment(author: String) = Comment(id = "t1_$author", author = author, age = "1h", body = "b", score = 1, depth = 0, accent = 0L)

    private fun thread() = """[
        {"kind":"Listing","data":{"children":[{"kind":"t3","data":{"id":"abc","name":"t3_abc","title":"t","subreddit":"elsewhere"}}]}},
        {"kind":"Listing","data":{"children":[{"kind":"t1","data":{"id":"c1","name":"t1_c1","author":"newbie",
          "author_fullname":"t2_n","body":"hello","score":1,"depth":0,"created_utc":1796000000.0,"replies":""}}]}}
    ]"""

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
}
