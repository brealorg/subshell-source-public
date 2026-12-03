package io.github.brealorg.subshell.communityposts

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.auth.PostMentionSearchPage
import io.github.brealorg.subshell.data.auth.reddit.redditPostMentionSearchJsonRequest
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.cache.SoftwareAesCipher
import io.github.brealorg.subshell.inbox.CommunityActivityRules
import io.github.brealorg.subshell.inbox.communityActivityGroups
import io.github.brealorg.subshell.inbox.postMentionsEnabled
import io.github.brealorg.subshell.inbox.toInboxItem
import io.github.brealorg.subshell.model.ActivityKind
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.SubshellSettings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * POSTMENTION01_A_POST_THAT_NAMES_YOU_IS_FOUND_V1 / POSTMENTION01_SEEN_MENTIONS_ARE_KEPT_BY_ID_V1
 * (owner 2026-11-30): Reddit's inbox lists u/name in comments only; a search for the name finds
 * posts that name the account, which Activity keeps and the shade shows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PostMention01Test {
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

    private fun post(
        id: String,
        body: String = "Thanks u/brealorg",
        title: String = "Post $id",
        author: String = "someone",
        community: String = "boostforreddit",
    ) = Post(
        id = "t3_$id",
        community = community,
        author = author,
        age = "1m",
        title = title,
        body = body,
        score = 1,
        comments = 0,
        kind = PostKind.TEXT,
        permalink = "/r/$community/comments/$id/slug/",
    )

    @Test
    fun onlyAPostThatNamesTheAccountCounts() {
        val posts = listOf(
            post("a", body = "Asking u/brealorg u/wchill"),
            post("b", body = "see /u/BrealOrg for patches"),
            post("c", body = "", title = "Question for u/brealorg"),
            post("d", body = "remote source github.com/brealorg/breal-morphe-patches"),
            post("e", body = "u/brealorg2 is someone else"),
            post("f", body = "plain brealorg without the prefix"),
            post("g", body = "my own post, u/brealorg", author = "brealorg"),
        )
        assertEquals(listOf("t3_a", "t3_b", "t3_c"), postMentionsOf(posts, "brealorg").map { it.id })
    }

    @Test
    fun theFirstCheckLearnsThenANewMentionIsKeptAndNotifiedOnce() = runBlocking {
        val store = CommunityActivityStore(context)
        val seen = PostMentionSeenStore(context)
        var page = listOf(post("a"))
        val notified = mutableListOf<String>()
        suspend fun run(now: Long) = runPostMentionCheck(
            accountStableId = account,
            username = "brealorg",
            load = { PostMentionSearchPage(page, null) },
            seenStore = seen,
            mutedNames = emptySet(),
            nowEpochMillis = now,
            recordFailure = {},
            record = { found -> store.record(account, found, now) },
            notify = { posts -> notified += posts.map { it.id }; posts.size },
        )

        run(1_000L)
        assertTrue(store.entries(account, 1_000L).isEmpty())
        assertTrue(notified.isEmpty())

        page = listOf(post("b"), post("a"))
        val second = run(2_000L)
        assertEquals(1, second.found)
        assertEquals(listOf("t3_b"), notified)
        val kept = store.entries(account, 2_000L).single()
        assertEquals(CommunityStream.MENTIONS, kept.stream)
        assertEquals("b", kept.postId)

        run(3_000L)
        assertEquals(listOf("t3_b"), notified)
    }

    @Test
    fun aPostTheSearchFindsLateIsStillNew() = runBlocking {
        val seen = PostMentionSeenStore(context)
        val notified = mutableListOf<String>()
        var page = listOf(post("a"))
        suspend fun run(now: Long) = runPostMentionCheck(
            account, "brealorg", { PostMentionSearchPage(page, null) }, seen, emptySet(), now, {}, {},
            { posts -> notified += posts.map { it.id }; posts.size },
        )
        run(1_000L)
        page = listOf(post("z"), post("a"))
        run(2_000L)
        // "b" is older than "z" but reached the search index after it.
        page = listOf(post("z"), post("b"), post("a"))
        run(3_000L)
        assertEquals(listOf("t3_z", "t3_b"), notified)
    }

    @Test
    fun aMutedCommunityIsKeptButNotNotified() = runBlocking {
        val store = CommunityActivityStore(context)
        val seen = PostMentionSeenStore(context)
        seen.save(account, emptyList(), 1_000L)
        val notified = mutableListOf<String>()
        runPostMentionCheck(
            account, "brealorg", { PostMentionSearchPage(listOf(post("m", community = "quiet")), null) }, seen, setOf("Quiet"), 2_000L, {},
            { found -> store.record(account, found, 2_000L) },
            { posts -> notified += posts.map { it.id }; posts.size },
        )
        assertTrue(notified.isEmpty())
        assertEquals("m", store.entries(account, 2_000L).single().postId)
    }

    @Test
    fun aMentionIsItsOwnRowBesideTheSamePostFromAWatchedCommunity() {
        val store = CommunityActivityStore(context)
        val found = post("x")
        store.record(account, listOf(found.communityActivityEntry("boostforreddit", 1_000L)), 1_000L)
        store.record(account, listOf(found.postMentionActivityEntry(2_000L)), 2_000L)
        val groups = communityActivityGroups(
            store.entries(account, 2_000L),
            CommunityActivityRules(showNsfw = true, isCommunityMuted = { false }, isCommunityHidden = { false }, readPostIds = emptySet()),
        )
        assertEquals(listOf(CommunityStream.MENTIONS, CommunityStream.POSTS), groups.map { it.stream })
        val row = groups.first().toInboxItem()
        assertEquals(ActivityKind.COMMUNITY_POSTS, row.kind)
        assertEquals("x", row.targetPostId)
        assertNull(row.targetCommentId)
        // Read in a feed or the post screen: the mention is read too.
        val read = communityActivityGroups(
            store.entries(account, 2_000L),
            CommunityActivityRules(showNsfw = true, isCommunityMuted = { false }, isCommunityHidden = { false }, readPostIds = setOf("x")),
        )
        assertFalse(read.first().unread)
    }

    @Test
    fun theSearchAsksForTheNewestPostsWithTheName() {
        val request = redditPostMentionSearchJsonRequest("u/brealorg")
        assertEquals(listOf("search"), request.pathSegments)
        val query = request.queryParameters.toMap()
        assertEquals("\"u/brealorg\"", query["q"])
        assertEquals("new", query["sort"])
        assertEquals("link", query["type"])
        assertEquals("25", query["limit"])
    }

    @Test
    fun theTypeIsOnByDefaultAndBackedUp() {
        assertTrue(SubshellSettings().notifyPostMentions)
        assertFalse(SubshellSettings.fromStorageMap(SubshellSettings(notifyPostMentions = false).toStorageMap()).notifyPostMentions)
        val older = SubshellSettings().toStorageMap() - SubshellSettings.NOTIFY_POST_MENTIONS
        assertTrue(SubshellSettings.fromStorageMap(older).notifyPostMentions)
        assertTrue(postMentionsEnabled(context))
    }

    @Test
    fun theNotificationNamesWhoAndWhereButNotAnNsfwTitle() {
        val resources = context.resources
        val text = postMentionNotificationText(resources, post("n", title = "History tab"), hideContent = false)
        assertEquals("u/someone mentioned you in r/boostforreddit", text.title)
        assertEquals("History tab", text.text)
        val nsfw = postMentionNotificationText(resources, post("n").copy(nsfw = true), hideContent = false)
        assertFalse(nsfw.text.contains("Post n"))
        val hidden = postMentionNotificationText(resources, post("n"), hideContent = true)
        assertEquals("subshell", hidden.title)
    }

    @Test
    fun logoutForgetsWhatWasSeen() {
        val seen = PostMentionSeenStore(context)
        seen.save(account, listOf("a"), 1_000L)
        forgetCommunityPostNotificationsForAccount(context, account)
        assertNull(seen.seen(account, 1_000L))
    }
}
