package io.github.brealorg.subshell.communityposts

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.auth.PostMentionSearchPage
import io.github.brealorg.subshell.data.auth.reddit.redditPostMentionSearchJsonRequest
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.cache.SoftwareAesCipher
import io.github.brealorg.subshell.inbox.guardedPostMentionCheck
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.ContentFilters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** POSTMENTION02_* (review of POSTMENTION01, 2026-11-30). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PostMention02Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = "reddit:first"
    private val sealBefore = CachePayloadSeal.production

    @Before
    fun setUp() {
        CachePayloadSeal.production = { CipherCachePayloadSeal(SoftwareAesCipher(keyByte = 1)) }
        context.getSharedPreferences(COMMUNITY_POST_SEEN_PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        CachePayloadSeal.production = sealBefore
    }

    private fun post(id: String, body: String = "Thanks u/brealorg", author: String = "someone", community: String = "boostforreddit") = Post(
        id = "t3_$id",
        community = community,
        author = author,
        age = "1m",
        title = "Post $id",
        body = body,
        score = 1,
        comments = 0,
        kind = PostKind.TEXT,
        permalink = "/r/$community/comments/$id/slug/",
    )

    /** A seen store that already took its baseline. */
    private fun seenAfterBaseline(vararg ids: String) = PostMentionSeenStore(context).also { it.save(account, ids.toList(), 1_000L) }

    // POSTMENTION02_AN_ESCAPED_NAME_IS_STILL_A_NAME_V1
    @Test
    fun aNameTheRichTextEditorEscapedIsFound() {
        val posts = listOf(post("a", body = "thanks u/subshell\\_dev for the build"))
        assertEquals(listOf("t3_a"), postMentionsOf(posts, "subshell_dev").map { it.id })
    }

    // POSTMENTION02_THE_SEARCH_PAGES_UNTIL_IT_MEETS_WHAT_WAS_SEEN_V1 + _THE_SEARCH_ASKS_FOR_U_SLASH_NAME_V1
    @Test
    fun aPageOfOnlyNewPostsIsFollowedByTheNext() = runBlocking {
        val seen = seenAfterBaseline("a")
        val asked = mutableListOf<String?>()
        val pages = mapOf(
            null to PostMentionSearchPage(listOf(post("e"), post("d")), "c1"),
            "c1" to PostMentionSearchPage(listOf(post("c"), post("a")), "c2"),
            "c2" to PostMentionSearchPage(listOf(post("0")), null),
        )
        val notified = mutableListOf<String>()
        runPostMentionCheck(
            account, "brealorg", { after -> asked += after; pages.getValue(after) }, seen, emptySet(), 2_000L, {}, {},
            { found -> notified += found.map { it.id }; found.size },
        )
        assertEquals(listOf(null, "c1"), asked)
        assertEquals(listOf("t3_e", "t3_d", "t3_c"), notified)
        val request = redditPostMentionSearchJsonRequest("brealorg", "c1").queryParameters.toMap()
        assertEquals("\"u/brealorg\"", request["q"])
        assertEquals("c1", request["after"])
    }

    // POSTMENTION02_BLOCKED_AND_FILTERED_AUTHORS_NAME_NOBODY_V1
    @Test
    fun aBlockedOrFilteredAuthorIsNeitherKeptNorNotified() = runBlocking {
        val store = CommunityActivityStore(context)
        val notified = mutableListOf<String>()
        var asked = 0
        runPostMentionCheck(
            account, "brealorg",
            { PostMentionSearchPage(listOf(post("x", author = "Harasser"), post("y", author = "friend")), null) },
            seenAfterBaseline(), emptySet(), 2_000L, {},
            { found -> store.record(account, found, 2_000L) },
            { found -> notified += found.map { it.id }; found.size },
            hiddenAuthor = { asked += 1; mentionAuthorHidden(ContentFilters(), setOf("u/harasser")) },
        )
        assertEquals(listOf("t3_y"), notified)
        assertEquals(listOf("y"), store.entries(account, 2_000L).map { it.postId })
        // Nothing new: the blocked list is not read at all.
        runPostMentionCheck(
            account, "brealorg", { PostMentionSearchPage(listOf(post("y")), null) }, PostMentionSeenStore(context),
            emptySet(), 3_000L, {}, {}, { 0 }, hiddenAuthor = { asked += 1; { false } },
        )
        assertEquals(1, asked)
    }

    // POSTMENTION02_A_CHECK_NOTIFIES_AT_MOST_FIVE_V1 + POSTMENTION02_ACTIVITY_KEEPS_MENTIONS_WITHOUT_NOTIFICATIONS_V1
    @Test
    fun atMostFiveNotifyAndActivityKeepsAllEvenWithTheTypeOff() = runBlocking {
        val store = CommunityActivityStore(context)
        val many = (1..8).map { post("p$it") }
        val notified = mutableListOf<String>()
        runPostMentionCheck(
            account, "brealorg", { PostMentionSearchPage(many, null) }, seenAfterBaseline(), emptySet(), 2_000L, {},
            { found -> store.record(account, found, 2_000L) },
            { found -> notified += found.map { it.id }; found.size },
        )
        assertEquals(MAX_NOTIFIED_POSTS_PER_COMMUNITY, notified.size)
        assertEquals(8, store.entries(account, 2_000L).size)

        notified.clear()
        runPostMentionCheck(
            account, "brealorg", { PostMentionSearchPage(listOf(post("q")), null) }, PostMentionSeenStore(context),
            emptySet(), 3_000L, {}, { found -> store.record(account, found, 3_000L) },
            { found -> notified += found.map { it.id }; found.size },
            notifyEnabled = false,
        )
        assertTrue(notified.isEmpty())
        assertTrue(store.entries(account, 3_000L).any { it.postId == "q" })
    }

    // POSTMENTION02_ONE_POST_IS_READ_EVERYWHERE_V1
    @Test
    fun onePostIsReadEverywhere() = runBlocking {
        val store = CommunityActivityStore(context)
        val shared = post("s")
        store.record(account, listOf(shared.communityActivityEntry("boostforreddit", 1_500L)), 1_500L)
        runPostMentionCheck(
            account, "brealorg", { PostMentionSearchPage(listOf(shared), null) }, seenAfterBaseline(),
            emptySet(), 2_000L, {}, { found -> store.record(account, found, 2_000L) }, { it.size },
        )
        val mention = store.entries(account, 2_000L).first { it.stream == CommunityStream.MENTIONS && it.postId == "s" }
        val both = store.samePostEntries(account, listOf(mention), 2_000L)
        assertEquals(setOf(CommunityStream.MENTIONS, CommunityStream.POSTS), both.map { it.stream }.toSet())
    }

    // POSTMENTION02_A_PROFILE_POST_IS_ON_A_PROFILE_V1 + POSTMENTION02_A_MENTION_SAYS_WHO_V1
    @Test
    fun aProfilePostIsNamedAsTheProfileAndOneMentionNamesItsAuthor() {
        assertEquals("u/bob", postPlaceLabel("u_bob"))
        assertEquals("r/subshell", postPlaceLabel("subshell"))
        val text = postMentionNotificationText(context.resources, post("n", community = "u_bob", author = "bob"), hideContent = false)
        assertEquals("u/bob mentioned you in u/bob", text.title)
        assertEquals(
            "u/bob mentioned you in a post in r/subshell",
            context.resources.getQuantityString(R.plurals.activity_post_mentions, 1, 1, "r/subshell", "u/bob"),
        )
    }

    // POSTMENTION02_A_FAILED_MENTION_CHECK_LEAVES_THE_REST_V1
    @Test
    fun aFailedMentionCheckIsRecordedAndCancellationPasses() = runBlocking {
        val failures = mutableListOf<Exception>()
        val result = guardedPostMentionCheck(check = { throw IllegalStateException("store") }, onFailure = { failures += it })
        assertNull(result)
        assertEquals(1, failures.size)
        try {
            guardedPostMentionCheck(check = { throw CancellationException("stop") }, onFailure = { failures += it })
            fail("cancellation was swallowed")
        } catch (_: CancellationException) {
        }
        assertEquals(1, failures.size)
    }
}
