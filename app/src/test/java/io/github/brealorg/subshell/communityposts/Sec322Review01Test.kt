package io.github.brealorg.subshell.communityposts

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.cache.SoftwareAesCipher
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.inbox.communityActivityGroups
import io.github.brealorg.subshell.inbox.communityActivityReadElsewhere
import io.github.brealorg.subshell.inbox.CommunityActivityRules
import io.github.brealorg.subshell.inbox.toInboxItem
import io.github.brealorg.subshell.model.ActivityKind
import io.github.brealorg.subshell.model.InboxItem
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.screens.inboxTabUnreadCounts
import io.github.brealorg.subshell.ui.screens.rememberCommunityActivityGroups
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

/**
 * SEC322REVIEW01 (review of #322, 2026-12-01): what watched communities brought stays in
 * Activity until it is read, a read is kept, the tab counts what the badge counts and a check
 * running through a logout writes nothing back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-w411dp-h891dp")
class Sec322Review01Test {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val accountId = "reddit:first"
    private val sealBefore = CachePayloadSeal.production
    private val now = System.currentTimeMillis()

    @Before
    fun setUp() {
        CachePayloadSeal.production = { CipherCachePayloadSeal(SoftwareAesCipher(keyByte = 1)) }
        context.getSharedPreferences(COMMUNITY_POST_SEEN_PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
        ensureWorkManagerInitialized(context)
    }

    @After
    fun tearDown() {
        CachePayloadSeal.production = sealBefore
    }

    private fun entry(
        thingId: String,
        stream: CommunityStream,
        community: String,
        foundAt: Long,
        postId: String = thingId,
        read: Boolean = false,
    ) = CommunityActivityEntry(
        stream = stream,
        community = community,
        thingId = thingId,
        postId = postId,
        title = "Title $thingId",
        excerpt = if (stream == CommunityStream.COMMENTS) "text" else null,
        author = "someone",
        foundAtEpochMillis = foundAt,
        read = read,
    )

    @Test
    fun aBusyCommentStreamNeverPushesOutAnUnreadMentionOrAnotherCommunitysPosts() {
        val store = CommunityActivityStore(context)
        store.record(accountId, listOf(entry("mention:m1", CommunityStream.MENTIONS, "quiet", now - 10_000, postId = "m1")), now - 10_000)
        store.record(accountId, listOf(entry("q1", CommunityStream.POSTS, "quiet", now - 9_000)), now - 9_000)
        repeat(3) { round ->
            store.record(
                accountId,
                (1..100).map { entry("t1_c${round}_$it", CommunityStream.COMMENTS, "busy", now - 8_000 + round * 1_000, postId = "p") },
                now - 8_000 + round * 1_000,
            )
        }
        val kept = store.entries(accountId, now)
        assertTrue("the mention stays", kept.any { it.thingId == "mention:m1" })
        assertTrue("the quiet community's post stays", kept.any { it.thingId == "q1" })
        assertEquals(
            CommunityActivityStore.MAX_ENTRIES_PER_COMMUNITY_STREAM,
            kept.count { it.stream == CommunityStream.COMMENTS },
        )
        assertEquals("t1_c2_1", kept.first().thingId)
    }

    @Test
    fun pastTheTotalReadEntriesGoBeforeUnreadOnes() {
        val store = CommunityActivityStore(context)
        val perStream = CommunityActivityStore.MAX_ENTRIES_PER_COMMUNITY_STREAM
        val communities = CommunityActivityStore.MAX_ENTRIES / perStream + 1
        store.record(accountId, listOf(entry("old-unread", CommunityStream.POSTS, "early", now - 60_000)), now - 60_000)
        (0 until communities).forEach { n ->
            store.record(
                accountId,
                (1..perStream).map { entry("r${n}_$it", CommunityStream.POSTS, "c$n", now - 50_000 + n, read = true) },
                now,
            )
        }
        val kept = store.entries(accountId, now)
        assertEquals(CommunityActivityStore.MAX_ENTRIES, kept.size)
        assertTrue("an older unread entry outlives newer read ones", kept.any { it.thingId == "old-unread" })
    }

    @Test
    fun aCheckThatStartedBeforeALogoutWritesNothingBack() {
        val store = CommunityActivityStore(context)
        val startedAt = CommunityActivityStore.accountGeneration(accountId)
        forgetCommunityPostNotificationsForAccount(context, accountId)
        store.record(accountId, listOf(entry("late", CommunityStream.POSTS, "kotlin", now)), now, startedAtGeneration = startedAt)
        assertEquals(emptyList<CommunityActivityEntry>(), store.entries(accountId, now))

        // A check that starts after the logout (a new sign-in) records again.
        val fresh = CommunityActivityStore.accountGeneration(accountId)
        store.record(accountId, listOf(entry("next", CommunityStream.POSTS, "kotlin", now)), now, startedAtGeneration = fresh)
        assertEquals(listOf("next"), store.entries(accountId, now).map { it.thingId })
    }

    @Test
    fun theActivityTabLeavesOutADismissedOrClearedCommunityRowAsTheBadgeDoes() {
        val rules = CommunityActivityRules(showNsfw = true, isCommunityMuted = { false }, isCommunityHidden = { false }, readPostIds = emptySet())
        val groups = communityActivityGroups(
            listOf(
                entry("a", CommunityStream.POSTS, "kotlin", now - 60_000),
                entry("b", CommunityStream.POSTS, "android", now - 30_000),
            ),
            rules,
        )
        val dismissed = groups.first { it.community == "kotlin" }.id
        val reddit = InboxItem(
            id = "t1_r", kind = ActivityKind.REPLY, title = "", sender = "alice", age = "1h",
            preview = "A reply", unread = true, createdEpochSeconds = now / 1000 - 3_600,
        )
        val items = listOf(reddit) + groups.map { it.toInboxItem() }
        assertEquals(3, inboxTabUnreadCounts(items, emptySet()).activity)
        assertEquals(2, inboxTabUnreadCounts(items, emptySet(), dismissedIds = setOf(dismissed)).activity)
        // Cleared up to now: the community rows go, Reddit's reply is still counted (unchanged).
        assertEquals(1, inboxTabUnreadCounts(items, emptySet(), clearBoundaryEpochSeconds = now / 1000).activity)
    }

    @Test
    fun aCommentIsReadOnlyWhenOpenedAndAPostReadElsewhereIsKeptRead() {
        val post = entry("p", CommunityStream.POSTS, "kotlin", now)
        val comment = entry("t1_c1", CommunityStream.COMMENTS, "kotlin", now, postId = "p")
        val other = entry("t1_c2", CommunityStream.COMMENTS, "kotlin", now, postId = "p")
        assertEquals(listOf(post), communityActivityReadElsewhere(listOf(post, comment, other), setOf("p"), openedCommentId = null))
        assertEquals(listOf(comment), communityActivityReadElsewhere(listOf(post, comment, other), emptySet(), openedCommentId = "C1"))
        assertEquals(emptyList<CommunityActivityEntry>(), communityActivityReadElsewhere(listOf(post.copy(read = true)), setOf("p"), null))
    }

    /** The store is read and written on Dispatchers.IO, which waitUntil alone does not let finish here. */
    private fun settle(condition: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) {
            composeRule.waitForIdle()
            if (condition()) return
            Thread.sleep(50)
        }
        assertTrue("condition not met in 5 s", condition())
    }

    @Test
    fun theAppKeepsAReadPostAndAnOpenedCommentReadInTheStore() {
        val store = CommunityActivityStore(context)
        store.record(
            accountId,
            listOf(
                entry("p", CommunityStream.POSTS, "kotlin", now),
                entry("t1_c1", CommunityStream.COMMENTS, "kotlin", now, postId = "q"),
                entry("t1_c2", CommunityStream.COMMENTS, "kotlin", now, postId = "q"),
            ),
            now,
        )
        val state = SubshellState(
            initialAccountSessions = listOf(
                AccountSessionSummary(
                    stableId = accountId,
                    username = "first_user",
                    source = AccountSessionSource.AUTHENTICATED,
                    state = AccountSessionState.CONNECTED,
                    providerLabel = "Reddit",
                ),
            ),
            initialActiveAccountId = accountId,
            initialInteractionSideConfigured = true,
        )
        composeRule.setContent { rememberCommunityActivityGroups(state, keepsReadState = true) }
        composeRule.runOnIdle { state.markPostRead("t3_p") }
        settle { store.entries(accountId, now).single { it.thingId == "p" }.read }

        // The read history cleared later: the row stays read.
        composeRule.runOnIdle { state.resetReadPostHistory() }
        composeRule.waitForIdle()
        assertTrue(store.entries(accountId, now).single { it.thingId == "p" }.read)

        // The comment opened (as its notification's link does): that comment only.
        composeRule.runOnIdle {
            state.open(
                Post(
                    id = "t3_q", community = "kotlin", author = "someone", age = "1m", title = "Post q",
                    score = 1, comments = 2, kind = PostKind.TEXT, permalink = "/r/kotlin/comments/q/slug/",
                ),
                commentId = "c1",
            )
        }
        settle { store.entries(accountId, now).single { it.thingId == "t1_c1" }.read }
        assertFalse(store.entries(accountId, now).single { it.thingId == "t1_c2" }.read)
    }
}
