package io.github.brealorg.subshell.ui.screens

import android.app.Application
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.REDDIT_MODERATION_AGGREGATE_QUEUE
import io.github.brealorg.subshell.data.account.RedditInboxUiState
import io.github.brealorg.subshell.data.account.RedditModerationUiState
import io.github.brealorg.subshell.data.account.RedditModeratorQueueItem
import io.github.brealorg.subshell.data.account.RedditModeratorQueueKind
import io.github.brealorg.subshell.data.account.RedditModmailConversation
import io.github.brealorg.subshell.data.account.RedditModmailUiState
import io.github.brealorg.subshell.data.account.RedditModmailUnreadCounts
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.inbox.ModQueueReadMarks
import io.github.brealorg.subshell.inbox.ModQueueReadStore
import io.github.brealorg.subshell.model.ActivityKind
import io.github.brealorg.subshell.model.InboxItem
import io.github.brealorg.subshell.ui.SubshellState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * INBOXSWIPE01 (owner 2026-12-16, on the Pixel 11: "0" on Mod until it was opened, then 22; the
 * same for Modmail; "swipe for lest"): the Mod, Queue and Modmail tabs count before they are
 * opened, a queue item swiped read leaves the count and the whole queue can be marked read, and
 * Activity, Messages and Modmail rows take the same swipe (and TalkBack the same actions).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class InboxSwipe01ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val account = AccountSessionSummary(
        stableId = "reddit:test",
        username = "connected-user",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )

    private lateinit var state: SubshellState
    private lateinit var marks: ModQueueReadMarks
    private val readSent = mutableListOf<String>()
    private val modmailRead = mutableListOf<Pair<List<String>, Boolean>>()
    private val modmailArchived = mutableListOf<Pair<String, Boolean>>()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        ensureWorkManagerInitialized(context)
        state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
            initialSwipeActionsEnabled = true,
        )
        marks = ModQueueReadMarks(
            store = ModQueueReadStore(context.getSharedPreferences("inbox-swipe-01-compose", Context.MODE_PRIVATE)),
            scope = CoroutineScope(Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private fun queueItem(id: String) = RedditModeratorQueueItem(
        fullname = "t3_$id",
        kind = RedditModeratorQueueKind.POST,
        communityName = "subshell",
        author = "someone",
        summary = "Queue post $id",
    )

    private val moderation = RedditModerationUiState(
        accountStableId = account.stableId,
        moderatedCommunities = setOf("subshell"),
        directoryLoaded = true,
        queueCommunityName = REDDIT_MODERATION_AGGREGATE_QUEUE,
        queueItems = listOf(queueItem("a"), queueItem("b")),
        queueLoaded = true,
    )

    private fun conversation(id: String, unread: Boolean) = RedditModmailConversation(
        id = id,
        communityName = "subshell",
        subject = "Mail $id",
        participantName = null,
        preview = "preview",
        lastUpdatedEpochSeconds = 1L,
        unread = unread,
        isInternal = false,
        messageCount = 1,
    )

    private val modmail = RedditModmailUiState(
        accountStableId = account.stableId,
        mailCommunities = setOf("subshell"),
        conversations = listOf(conversation("m1", unread = true)),
        loaded = true,
        unreadCounts = RedditModmailUnreadCounts(new = 1),
    )

    private fun inboxItem(id: String, kind: ActivityKind, unread: Boolean) = InboxItem(
        id = id,
        kind = kind,
        title = "Title $id",
        sender = "someone_else",
        age = "1h",
        preview = "Preview $id",
        unread = unread,
    )

    private fun show(items: List<InboxItem> = emptyList()) {
        composeRule.setContent {
            CompositionLocalProvider(LocalModQueueReadMarks provides marks) {
                InboxScreen(
                    state = state,
                    redditInboxState = RedditInboxUiState(accountStableId = account.stableId, items = items, loaded = true),
                    onMarkRedditInboxRead = { _, id -> readSent += id },
                    redditModerationState = moderation,
                    redditModmailState = modmail,
                    onSetRedditModmailReadFromList = { _, ids, unread -> modmailRead += ids to unread },
                    onSetRedditModmailArchivedFromList = { _, id, archived -> modmailArchived += id to archived },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun tab(label: String) =
        hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun tabsWith(label: String, badge: String) =
        composeRule.onAllNodes(tab(label) and hasText(badge)).fetchSemanticsNodes().size

    private fun select(label: String) {
        composeRule.onAllNodes(tab(label)).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    private fun swipe(text: String, towardsLeft: Boolean) {
        composeRule.onAllNodesWithText(text).onFirst().performTouchInput {
            // The whole row, inside the window: a start outside it reaches nothing.
            val near = left + 8.dp.toPx()
            val far = right - 8.dp.toPx()
            if (towardsLeft) {
                swipeLeft(startX = far, endX = near, durationMillis = 300L)
            } else {
                swipeRight(startX = near, endX = far, durationMillis = 300L)
            }
        }
        composeRule.waitForIdle()
    }

    private fun newBadges() = composeRule.onAllNodesWithText("New").fetchSemanticsNodes().size

    @Test
    fun theModTabCountsTheQueueAndModmailBeforeItIsOpened() {
        show()

        // Two queue items and one unread conversation, on the Activity tab.
        assertEquals(1, tabsWith("Mod", "3"))
        select("Mod")
        assertEquals(1, tabsWith("Queue", "2"))
        assertEquals(1, tabsWith("Modmail", "1"))
    }

    @Test
    fun aQueueItemSwipedReadLeavesTheCountAndCanBeSwipedBack() {
        show()
        select("Mod")
        assertEquals(2, newBadges())

        swipe("Queue post a", towardsLeft = true)

        assertEquals(1, tabsWith("Queue", "1"))
        assertEquals(1, newBadges())
        assertTrue(marks.marks.value[account.stableId].orEmpty().contains("t3_a:0"))

        swipe("Queue post a", towardsLeft = true)
        assertEquals(1, tabsWith("Queue", "2"))
    }

    @Test
    fun theWholeQueueIsMarkedReadAtOnceAndStaysInTheList() {
        show()
        select("Mod")

        composeRule.onAllNodesWithContentDescription("Mark the whole queue as read").onFirst().performClick()
        composeRule.waitForIdle()

        assertEquals(0, composeRule.onAllNodes(tab("Queue") and hasText("2")).fetchSemanticsNodes().size)
        assertEquals(0, newBadges())
        assertEquals(1, composeRule.onAllNodesWithText("Queue post a").fetchSemanticsNodes().size)
        assertEquals(1, composeRule.onAllNodesWithText("Queue post b").fetchSemanticsNodes().size)
    }

    @Test
    fun aModmailRowIsMarkedAndArchivedFromTheList() {
        show()
        select("Mod")
        select("Modmail")

        swipe("Mail m1", towardsLeft = true)
        swipe("Mail m1", towardsLeft = false)

        assertEquals(listOf(listOf("m1") to false), modmailRead)
        assertEquals(listOf("m1" to true), modmailArchived)
    }

    @Test
    fun anActivityRowIsMarkedReadAndADismissedUnreadRowIsReadToo() {
        show(listOf(inboxItem("t1_a", ActivityKind.REPLY, unread = true), inboxItem("t1_b", ActivityKind.REPLY, unread = true)))

        swipe("Title t1_a", towardsLeft = true)
        assertEquals(listOf("t1_a"), readSent)

        swipe("Title t1_b", towardsLeft = false)
        assertEquals(listOf("t1_a", "t1_b"), readSent)
        assertTrue("t1_b" in state.dismissedInboxActivityIds(account.stableId))
    }

    @Test
    fun talkBackGetsTheSwipeActionsOnTheRow() {
        show(listOf(inboxItem("t1_a", ActivityKind.REPLY, unread = true)))

        val labels = composeRule.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions),
        ).fetchSemanticsNodes().flatMap { node ->
            node.config[SemanticsActions.CustomActions].map { it.label }
        }
        assertTrue(labels.toString(), "Mark read" in labels && "Dismiss" in labels)
    }
}
