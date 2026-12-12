package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.LiveCommentsRead
import io.github.brealorg.subshell.data.account.RedditCommentsUiState
import io.github.brealorg.subshell.data.auth.reddit.mergeLiveCommentsIntoThread
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.ui.screens.PostScreen
import io.github.brealorg.subshell.ui.screens.liveCommentsToAdd
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FOLLOWTHREAD02: Live in an open thread. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class FollowThread02ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = AccountSessionSummary(
        stableId = "reddit:me",
        username = "me_user",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )
    private val post = SampleData.posts.first().copy(id = "t3_live", comments = 30)

    private fun comment(id: String, body: String, parent: String = "t3_live") = Comment(
        id = id, author = "someone", age = "1h", body = body, score = 1, depth = 0, accent = 0xFF336699, parentId = parent,
    )

    private var thread by mutableStateOf(RedditCommentsUiState())
    private val loadedSorts = mutableListOf<RedditCommentSort>()
    private var answer: LiveCommentsRead = LiveCommentsRead.Loaded(emptyList(), emptyMap())
    private var reads = 0
    private lateinit var state: SubshellState

    private fun show() {
        ensureWorkManagerInitialized(context)
        state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        val coordinator = testVideoPlaybackCoordinator(context)
        val live = LiveThreadEntryPoints(
            read = { _, _, _ ->
                reads += 1
                answer
            },
            merge = { _, _, comments ->
                thread = thread.copy(
                    comments = mergeLiveCommentsIntoThread(thread.comments, comments),
                    contentRevision = thread.contentRevision + 1,
                )
                true
            },
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalVideoPlaybackCoordinator provides coordinator, LocalLiveThread provides live) {
                PostScreen(
                    post = post,
                    state = state,
                    onBack = {},
                    redditCommentsState = thread,
                    onRetryRedditComments = { accountId, postId, sort ->
                        loadedSorts += sort
                        thread = RedditCommentsUiState(
                            accountStableId = accountId,
                            postId = postId,
                            sort = sort,
                            comments = (1..30).map { index -> comment("t1_a$index", "Older comment $index") },
                            fullDiscussionLoaded = true,
                            contentRevision = thread.contentRevision + 1,
                        )
                    },
                )
            }
        }
        settle()
    }

    private fun settle(ms: Long = 1_000) {
        composeRule.mainClock.advanceTimeBy(ms)
        composeRule.waitForIdle()
    }

    private fun count(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun turnLiveOn() {
        composeRule.onNodeWithText("Best").performClick()
        settle()
        composeRule.onNodeWithText("Live").performClick()
        settle()
    }

    private fun scrollTo(index: Int) {
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(index)
        settle()
    }

    private fun newComments(vararg ids: String) {
        answer = LiveCommentsRead.Loaded(ids.map { comment(it, "New comment $it") }, emptyMap())
    }

    @Test
    fun liveReadsTheNewSortAndTheOldSortComesBack() {
        show()
        assertEquals(listOf(RedditCommentSort.BEST), loadedSorts)
        settle(60_000)
        assertEquals("nothing is read before Live is on", 0, reads)

        turnLiveOn()
        assertEquals(RedditCommentSort.NEW, loadedSorts.last())
        settle(15_000)
        assertEquals(1, reads)

        composeRule.onNodeWithText("Live").performClick()
        settle(60_000)
        assertEquals(1, reads)
        assertEquals(RedditCommentSort.BEST, loadedSorts.last())
        assertEquals(1, count("Best"))
    }

    @Test
    fun atTheTopNewCommentsComeInByThemselves() {
        show()
        turnLiveOn()
        scrollTo(0)
        newComments("t1_n1")
        settle(15_000)

        assertEquals("t1_n1", thread.comments.first().id)
        assertEquals(0, count("1 new comment"))
    }

    @Test
    fun furtherDownTheyWaitUntilTheReaderAsks() {
        show()
        turnLiveOn()
        scrollTo(20)
        val before = thread.comments
        newComments("t1_n1", "t1_n2")
        settle(15_000)
        assertEquals(before, thread.comments)
        assertEquals(1, count("2 new comments"))

        // A later read without them does not lose them.
        newComments("t1_n3")
        settle(15_000)
        assertEquals(1, count("3 new comments"))

        composeRule.onNodeWithText("3 new comments").performClick()
        settle(2_000)
        assertEquals(setOf("t1_n1", "t1_n2", "t1_n3"), thread.comments.take(3).map(Comment::id).toSet())
        assertEquals(1, count("New comment t1_n3"))
        assertEquals(0, count("3 new comments"))
    }

    @Test
    fun nothingComesInWhileAReplyIsWritten() {
        show()
        turnLiveOn()
        scrollTo(0)
        composeRule.runOnIdle { assertEquals(true, state.openCommentComposer(post, thread.comments.first())) }
        settle()
        val before = thread.comments
        newComments("t1_n1")
        settle(15_000)
        assertEquals(before, thread.comments)

        composeRule.runOnIdle { state.closeCommentComposer() }
        settle()
        scrollTo(0)
        assertEquals("t1_n1", thread.comments.first().id)
    }

    @Test
    fun aRateLimitTurnsLiveOff() {
        show()
        turnLiveOn()
        answer = LiveCommentsRead.Failed(rateLimited = true)
        settle(15_000)
        assertEquals(0, count("Live"))
        settle(60_000)
        assertEquals(1, reads)
    }

    @Test
    fun oneMissedAnswerIsNotTheEndButAMinuteWithoutOneIs() {
        show()
        turnLiveOn()
        answer = LiveCommentsRead.Failed(rateLimited = false)
        settle(15_000)
        assertEquals(1, count("Live"))
        settle(60_000)
        assertEquals(0, count("Live"))
        assertEquals(4, reads)
    }

    @Test
    fun onlyCommentsWithAPlaceAreCounted() {
        val read = listOf(
            comment("t1_r2", "reply to a new one", parent = "t1_r1"),
            comment("t1_r1", "reply", parent = "t1_a"),
            comment("t1_a", "shown"),
            comment("t1_x", "parent not loaded", parent = "t1_zz"),
            comment("t1_y", "parent behind the more row", parent = "t1_m1"),
            comment("t1_m1", "behind the more row"),
        )
        val more = comment("more:1", "").copy(moreChildIds = listOf("m1"), moreCount = 1)
        val thread = listOf(comment("t1_a", "shown").copy(children = listOf(more)))
        val known = knownCommentIds(thread)
        assertEquals("the more row's comment is known", true, "t1_m1" in known)
        assertEquals(listOf("t1_r1", "t1_r2"), liveCommentsToAdd(thread, known, read).map(Comment::id))
    }
}
