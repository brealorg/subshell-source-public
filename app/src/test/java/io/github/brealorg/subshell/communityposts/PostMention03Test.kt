package io.github.brealorg.subshell.communityposts

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.auth.CommunityReadFailure
import io.github.brealorg.subshell.data.auth.PostMentionSearchPage
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.cache.SoftwareAesCipher
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.inbox.CommunityActivityGroup
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.ContentFilterType
import io.github.brealorg.subshell.ui.ContentFilters
import io.github.brealorg.subshell.ui.ScopedContentFilter
import io.github.brealorg.subshell.ui.screens.communityActivityTitle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** POSTMENTION03_* (review of POSTMENTION02, 2026-11-30). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PostMention03Test {
    @get:Rule
    val composeRule = createComposeRule()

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

    private fun seenAfterBaseline(vararg ids: String) = PostMentionSeenStore(context).also { it.save(account, ids.toList(), 1_000L) }

    // POSTMENTION03_A_MENTION_IS_ANNOUNCED_BY_THE_MENTION_CHECK_V1
    @Test
    fun theCommunityCheckLeavesAMentionToTheMentionCheckOnlyWhileThatOneNotifies() {
        val posts = listOf(post("a"), post("b", body = "no names here"))
        assertEquals(listOf("t3_b"), communityCheckLeavesMentions(posts, "brealorg", mentionCheckNotifies = true).map { it.id })
        assertEquals(listOf("t3_a", "t3_b"), communityCheckLeavesMentions(posts, "brealorg", mentionCheckNotifies = false).map { it.id })
    }

    // POSTMENTION03_THE_SEARCH_PAGES_ONLY_WHILE_IT_FINDS_NEW_MENTIONS_V1
    @Test
    fun anAccountNeverNamedReadsOnePage() = runBlocking {
        var asked = 0
        val loose = (1..25).map { post("x$it", body = "brealorg without the prefix") }
        runPostMentionCheck(
            account, "brealorg", { asked += 1; PostMentionSearchPage(loose, "next") }, seenAfterBaseline(),
            emptySet(), 2_000L, {}, {}, { it.size },
        )
        assertEquals(1, asked)
    }

    // POSTMENTION03_A_LATER_PAGE_THAT_FAILS_KEEPS_THE_EARLIER_ONES_V1
    @Test
    fun aFailedSecondPageKeepsTheFirst() = runBlocking {
        val failures = mutableListOf<FailureDetails>()
        val notified = mutableListOf<String>()
        runPostMentionCheck(
            account, "brealorg",
            { after ->
                if (after == null) {
                    PostMentionSearchPage(listOf(post("n")), "c1")
                } else {
                    throw CommunityReadFailure(FailureDetails(httpStatusCode = 429, retryable = true))
                }
            },
            seenAfterBaseline(), emptySet(), 2_000L, { failures += it }, {},
            { found -> notified += found.map { it.id }; found.size },
        )
        assertEquals(listOf("t3_n"), notified)
        assertEquals(1, failures.size)
    }

    // POSTMENTION03_SCOPED_USER_FILTERS_COUNT_TOO_V1
    @Test
    fun aUserFilteredInOneCommunityIsHiddenThereOnly() {
        val filters = ContentFilters(scoped = setOf(ScopedContentFilter(ContentFilterType.USER, "troll", "x")))
        val hidden = mentionAuthorHidden(filters, blocked = setOf("Blocked"))
        assertTrue(hidden(post("1", author = "troll", community = "x")))
        assertFalse(hidden(post("2", author = "troll", community = "y")))
        assertTrue(hidden(post("3", author = "blocked", community = "y")))
        assertFalse(hidden(post("4", author = "friend", community = "x")))
    }

    // POSTMENTION03_WHAT_WAS_SEEN_IS_SAVED_BEFORE_THE_NOTIFICATION_V1
    @Test
    fun whatWasSeenIsSavedBeforeTheNotification() = runBlocking {
        val seen = seenAfterBaseline()
        try {
            runPostMentionCheck(
                account, "brealorg", { PostMentionSearchPage(listOf(post("s")), null) }, seen, emptySet(), 2_000L, {}, {},
                { error("the shade refused") },
            )
        } catch (_: IllegalStateException) {
        }
        assertTrue("s" in seen.seen(account, 2_000L).orEmpty())
    }

    // POSTMENTION03_ACTIVITY_LABELS_FOLLOW_THE_READERS_STYLE_V1
    @Test
    fun aMentionRowUsesTheLabelTheOtherRowsUse() {
        val entry = post("m", community = "android").postMentionActivityEntry(2_000L)
        val group = CommunityActivityGroup(
            id = "g", stream = CommunityStream.MENTIONS, community = "android", foundAtEpochMillis = 2_000L,
            entries = listOf(entry), unread = true,
        )
        var title = ""
        composeRule.setContent { title = communityActivityTitle(group, communityLabel = "android") }
        composeRule.waitForIdle()
        assertEquals("u/someone mentioned you in a post in android", title)
    }
}
