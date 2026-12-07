package io.github.brealorg.subshell.accountfilter

import io.github.brealorg.subshell.data.network.NetworkBearerTokenProvider
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.data.network.reddit.RedditReadListingDto
import io.github.brealorg.subshell.data.network.reddit.listingAuthors
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.AccountFilter
import io.github.brealorg.subshell.ui.AuthorFacts
import io.github.brealorg.subshell.ui.CONTENT_FILTER_AUTHORS_KEY
import io.github.brealorg.subshell.ui.CONTENT_FILTER_STORAGE_KEYS
import io.github.brealorg.subshell.ui.ContentFilters
import io.github.brealorg.subshell.ui.FeedSource
import io.github.brealorg.subshell.ui.homeFiltersHide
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * FEEDFILTER01_* (owner 2026-12-06, docs/feed-filter-investigation.md): All and Popular can
 * hide posts from accounts below or above the reader's limits; unknown authors are shown.
 */
class FeedFilter01Test {
    private val nowSeconds = 1_796_000_000L // 2026-12-01
    private val day = 86_400L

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

    // FEEDFILTER01_ACCOUNTS_IN_ALL_AND_POPULAR_ARE_FILTERED_V1
    @Test
    fun eachLimitHidesOnlyWhatItNamesAndNothingWhenOff() {
        val filter = AccountFilter(enabled = true, minCommentKarma = 100, minAccountAgeDays = 30, maxPostKarma = 1_000_000L)
        val ordinary = AuthorFacts(commentKarma = 5_000, postKarma = 20_000, createdEpochSeconds = nowSeconds - 400 * day)
        assertFalse(filter.hidesAuthor(ordinary, nowSeconds))
        assertTrue(filter.hidesAuthor(ordinary.copy(commentKarma = 99), nowSeconds))
        assertTrue(filter.hidesAuthor(ordinary.copy(createdEpochSeconds = nowSeconds - 29 * day), nowSeconds))
        assertTrue(filter.hidesAuthor(ordinary.copy(postKarma = 1_000_001L), nowSeconds))
        assertFalse(filter.hidesAuthor(ordinary.copy(noVisibleComments = true), nowSeconds))
        // FEEDFILTER02_A_HIDDEN_PROFILE_COUNTS_ONLY_WITH_LITTLE_KARMA_V1
        assertFalse(filter.copy(noVisibleComments = true).hidesAuthor(ordinary.copy(noVisibleComments = true), nowSeconds))
        assertTrue(
            filter.copy(noVisibleComments = true).hidesAuthor(ordinary.copy(commentKarma = 999, noVisibleComments = true), nowSeconds),
        )
        assertFalse(filter.copy(maxPostKarma = 0L).hidesAuthor(ordinary.copy(postKarma = 15_000_000L), nowSeconds))
        // FEEDFILTER01_UNKNOWN_IS_SHOWN_V1
        assertFalse(filter.hidesAuthor(null, nowSeconds))
        assertFalse(filter.copy(enabled = false).hidesAuthor(ordinary.copy(commentKarma = 0), nowSeconds))
    }

    @Test
    fun theFilterIsStoredWithTheContentFiltersAndOffByDefault() {
        val filter = AccountFilter(enabled = true, minCommentKarma = 1_000, minAccountAgeDays = 7, maxPostKarma = 10_000_000L, noVisibleComments = true)
        val stored = ContentFilters(accounts = filter).toStorageMap()
        assertTrue(CONTENT_FILTER_AUTHORS_KEY in CONTENT_FILTER_STORAGE_KEYS)
        assertEquals(filter, ContentFilters.fromStorageMap(stored).accounts)
        // An older backup or a fresh install has no key: off, with the default limits.
        assertEquals(AccountFilter(), ContentFilters.fromStorageMap(emptyMap()).accounts)
        assertFalse(AccountFilter().enabled)
        assertEquals(AccountFilter(), AccountFilter.decode("garbage"))
    }

    // FEEDFILTER01_NEVER_HIDES_WHAT_THE_READER_CHOSE_V1
    @Test
    fun joinedFollowedOwnModeratorAndAdminPostsAreShown() {
        AccountFilterFacts.configure(
            filter = AccountFilter(enabled = true, minCommentKarma = 100),
            joined = setOf("Mine"),
            followed = setOf("Friend"),
            ownName = "me",
        )
        val low = AuthorFacts(commentKarma = 1, postKarma = 1, createdEpochSeconds = nowSeconds - 999 * day)
        listOf("stranger", "friend", "me", "mod", "admin").forEach { AccountFilterFacts.record(it, low) }
        AccountFilterFacts.record("admin", low.copy(admin = true))

        assertTrue(AccountFilterFacts.hides(post("stranger")))
        assertFalse(AccountFilterFacts.hides(post("stranger", community = "r/mine")))
        assertFalse(AccountFilterFacts.hides(post("Friend")))
        assertFalse(AccountFilterFacts.hides(post("me")))
        assertFalse(AccountFilterFacts.hides(post("mod").copy(moderatorPost = true)))
        assertFalse(AccountFilterFacts.hides(post("admin")))
        assertFalse("unknown authors are shown", AccountFilterFacts.hides(post("nobody_known")))
    }

    @Test
    fun onlyAllAndPopularUseTheAccountFilter() {
        val hidesEveryone: (Post) -> Boolean = { true }
        val filters = ContentFilters()
        assertTrue(homeFiltersHide(filters, FeedSource.ALL, topicHides = { false }, accountHides = hidesEveryone)(post("a")))
        assertTrue(homeFiltersHide(filters, FeedSource.POPULAR, topicHides = { false }, accountHides = hidesEveryone)(post("a")))
        assertFalse(homeFiltersHide(filters, FeedSource.HOME, topicHides = { false }, accountHides = hidesEveryone)(post("a")))
    }

    // FEEDFILTER01_ONE_REQUEST_READS_A_PAGES_AUTHORS_V1
    @Test
    fun aPageCostsOneLookupAndKnownAuthorsCostNothing() = runBlocking {
        AccountFilterFacts.configure(AccountFilter(enabled = true), emptySet(), emptySet(), "me")
        val calls = Calls { request ->
            assertEquals("api/user_data_by_account_ids", request.url.pathSegments.joinToString("/"))
            200 to """{"t2_a":{"name":"alice","comment_karma":5,"link_karma":7,"created_utc":${nowSeconds - day}.0},
                       "t2_b":{"name":"bob","comment_karma":900,"link_karma":3,"created_utc":1500000000.0}}"""
        }
        val page = listing("""{"author":"alice","author_fullname":"t2_a"}""", """{"author":"bob","author_fullname":"t2_b"}""",
            """{"author":"alice","author_fullname":"t2_a"}""", """{"author":"[deleted]"}""")
        AccountFilterFacts.resolve(client(calls), page.listingAuthors())
        assertEquals(1, calls.requests.size)
        assertEquals(setOf("t2_a", "t2_b"), calls.requests.single().url.queryParameter("ids")!!.split(",").toSet())
        assertEquals(5L, AccountFilterFacts.factsFor("alice")?.commentKarma)
        assertTrue(AccountFilterFacts.hides(post("alice")))
        assertFalse(AccountFilterFacts.hides(post("bob")))

        AccountFilterFacts.resolve(client(calls), page.listingAuthors())
        assertEquals("authors known for a day are not asked again", 1, calls.requests.size)
    }

    @Test
    fun aFailedLookupHidesNothing() = runBlocking {
        AccountFilterFacts.configure(AccountFilter(enabled = true), emptySet(), emptySet(), "me")
        val calls = Calls { 500 to "{}" }
        AccountFilterFacts.resolve(client(calls), listOf(ListingAuthor("alice", "t2_a", null)))
        assertNull(AccountFilterFacts.factsFor("alice"))
        assertFalse(AccountFilterFacts.hides(post("alice")))
    }

    @Test
    fun anOffFilterSendsNothing() = runBlocking {
        val calls = Calls { 200 to "{}" }
        AccountFilterFacts.resolve(client(calls), listOf(ListingAuthor("alice", "t2_a", null)))
        assertEquals(0, calls.requests.size)
    }

    // FEEDFILTER01_NO_VISIBLE_COMMENTS_IS_WHAT_IS_CHECKED_V1
    @Test
    fun noVisibleCommentsIsAskedOnlyForAuthorsItCanHide() = runBlocking {
        AccountFilterFacts.configure(
            AccountFilter(enabled = true, minCommentKarma = 100, minAccountAgeDays = 0, noVisibleComments = true),
            emptySet(), emptySet(), "me",
        )
        val calls = Calls { request ->
            val path = request.url.pathSegments.joinToString("/")
            when (path) {
                "api/user_data_by_account_ids" -> 200 to """{
                    "t2_q":{"name":"quiet","comment_karma":900,"link_karma":1,"created_utc":1500000000.0},
                    "t2_t":{"name":"talker","comment_karma":900,"link_karma":1,"created_utc":1500000000.0},
                    "t2_l":{"name":"low","comment_karma":3,"link_karma":1,"created_utc":1500000000.0},
                    "t2_b":{"name":"big","comment_karma":50000,"link_karma":1,"created_utc":1500000000.0}}"""
                "user/quiet/comments" -> 200 to """{"kind":"Listing","data":{"after":null,"children":[]}}"""
                "user/big/comments" -> 200 to """{"kind":"Listing","data":{"after":null,"children":[]}}"""
                "user/talker/comments" -> 200 to """{"kind":"Listing","data":{"after":"t1_x","children":[{"kind":"t1","data":{}}]}}"""
                else -> 404 to "{}"
            }
        }
        AccountFilterFacts.resolve(
            client(calls),
            listOf(
                ListingAuthor("quiet", "t2_q", null),
                ListingAuthor("talker", "t2_t", null),
                ListingAuthor("low", "t2_l", null),
                ListingAuthor("big", "t2_b", null),
            ),
        )
        val paths = calls.requests.map { it.url.pathSegments.joinToString("/") }
        assertFalse("an author already hidden is not asked", "user/low/comments" in paths)
        assertFalse("an author with 1 000 or more comment karma is not asked", "user/big/comments" in paths)
        assertFalse(AccountFilterFacts.hides(post("big")))
        assertEquals("1", calls.requests.first { it.url.encodedPath.endsWith("/comments") }.url.queryParameter("limit"))
        assertTrue(AccountFilterFacts.hides(post("quiet")))
        assertFalse(AccountFilterFacts.hides(post("talker")))
        assertTrue(AccountFilterFacts.hides(post("low")))
    }

    @Test
    fun theListingNamesEachAuthorWithItsIdAndDistinguish() {
        val authors = listing(
            """{"author":"alice","author_fullname":"t2_a","distinguished":"admin"}""",
            """{"author":"[deleted]","author_fullname":null}""",
        ).listingAuthors()
        assertEquals(listOf(ListingAuthor("alice", "t2_a", "admin"), ListingAuthor("[deleted]", null, null)), authors)
    }

    private fun post(author: String, community: String = "r/somewhere") = Post(
        id = "t3_$author$community",
        community = community,
        author = author,
        age = "1h",
        title = "title",
        score = 1,
        comments = 0,
        kind = PostKind.TEXT,
    )

    private fun listing(vararg children: String): RedditReadListingDto = SubshellNetworkJson.providerJson.decodeFromString(
        RedditReadListingDto.serializer(),
        """{"kind":"Listing","data":{"after":null,"children":[${children.joinToString(",") { """{"kind":"t3","data":$it}""" }}]}}""",
    )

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
