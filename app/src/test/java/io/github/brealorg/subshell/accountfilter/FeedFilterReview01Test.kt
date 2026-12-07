package io.github.brealorg.subshell.accountfilter

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.network.NetworkBearerTokenProvider
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FEEDFILTERREVIEW01_*: the findings of the account filter's code review (2026-12-07). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FeedFilterReview01Test {
    @Before
    fun setUp() = AccountFilterFacts.clearForTest()

    @After
    fun tearDown() = AccountFilterFacts.clearForTest()

    // FEEDFILTERREVIEW01_AN_ADMIN_IS_NEVER_HIDDEN_WHATEVER_IS_KNOWN_V1
    @Test
    fun anAdminWhoseFactsAreKnownIsStillNeverHidden() = runBlocking {
        AccountFilterFacts.configure(AccountFilter(enabled = true, minAccountAgeDays = 0, maxPostKarma = 100_000), emptySet(), emptySet(), "me")
        // Read in a thread earlier: the thread lookup does not know who is an admin.
        AccountFilterFacts.record("staff", AuthorFacts(commentKarma = 9_000, postKarma = 5_000_000, createdEpochSeconds = 1_300_000_000L))
        assertTrue("known facts alone hide them", AccountFilterFacts.hides(post("staff")))
        val calls = Calls { 404 to "{}" }
        AccountFilterFacts.resolve(client(calls), listOf(ListingAuthor("staff", "t2_s", "admin")))
        assertTrue("nothing is asked about a known author", calls.requests.isEmpty())
        assertFalse(AccountFilterFacts.hides(post("staff")))
    }

    // FEEDFILTERREVIEW01_NO_KARMA_IS_CHECKED_TOO_V1
    @Test
    fun anAuthorWithNoCommentKarmaIsCheckedForVisibleComments() = runBlocking {
        AccountFilterFacts.configure(
            AccountFilter(enabled = true, minCommentKarma = 0, minAccountAgeDays = 0, noVisibleComments = true),
            emptySet(), emptySet(), "me",
        )
        val calls = Calls { request ->
            when (request.url.pathSegments.joinToString("/")) {
                "api/user_data_by_account_ids" -> 200 to """{"t2_z":{"name":"zero","comment_karma":0,"link_karma":1,"created_utc":1500000000.0}}"""
                "user/zero/comments" -> 200 to """{"kind":"Listing","data":{"after":null,"children":[]}}"""
                else -> 404 to "{}"
            }
        }
        AccountFilterFacts.resolve(client(calls), listOf(ListingAuthor("zero", "t2_z", null)))
        assertTrue(calls.requests.any { it.url.encodedPath.endsWith("/user/zero/comments") })
        assertTrue(AccountFilterFacts.hides(post("zero")))
    }

    // FEEDFILTERREVIEW01_THE_STORE_IS_OPENED_ONCE_V1
    @Test
    fun installedTwiceTheStoreIsOpenedOnce() {
        val before = factsThreads()
        val context = ApplicationProvider.getApplicationContext<Application>()
        AccountFilterFacts.install(context)
        AccountFilterFacts.install(context)
        AccountFilterFacts.install(context)
        Thread.sleep(300)
        assertEquals(1, factsThreads() - before)
    }

    // FEEDFILTERREVIEW01_WHAT_WAS_SHOWN_OUTLIVES_THE_SCREEN_V1
    @Test
    fun whatAFeedOrThreadShowedIsKeptPerKey() {
        AccountFilterFacts.seenPostIds("all|a") += "t3_x"
        AccountFilterFacts.commentDecisions("visit|1")["t1_x"] = false
        assertTrue("t3_x" in AccountFilterFacts.seenPostIds("all|a"))
        assertFalse("t3_x" in AccountFilterFacts.seenPostIds("all|b"))
        assertSame(AccountFilterFacts.commentDecisions("visit|1"), AccountFilterFacts.commentDecisions("visit|1"))
        assertEquals(false, AccountFilterFacts.commentDecisions("visit|1")["t1_x"])
    }

    private fun factsThreads() = Thread.getAllStackTraces().keys.count { it.name == "account-facts" && it.isAlive }

    private fun post(author: String) =
        Post(id = "t3_$author", community = "r/somewhere", author = author, age = "1h", title = "t", score = 1, comments = 0, kind = PostKind.TEXT)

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
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        override fun newCall(request: Request): Call = client.newCall(request)
    }
}
