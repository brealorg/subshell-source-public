package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.accountfilter.AccountFilterFacts
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.FakeSubshellRepository
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.RepositoryResult
import io.github.brealorg.subshell.data.SubshellRepository
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.RedditCommentsUiState
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.AccountFilter
import io.github.brealorg.subshell.ui.AuthorFacts
import io.github.brealorg.subshell.ui.FeedSource
import io.github.brealorg.subshell.ui.PostLayout
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FEEDFILTERREVIEW01_*: what the reader sees of the account filter review's fixes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class FeedFilterReview01ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = AccountSessionSummary(
        stableId = "reddit:me",
        username = "me",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )
    private val newbie = AuthorFacts(commentKarma = 2, postKarma = 1, createdEpochSeconds = 1_500_000_000L)
    private val filter = AccountFilter(enabled = true, minCommentKarma = 100, minAccountAgeDays = 0, inComments = true)

    @Before
    fun setUp() {
        AccountFilterFacts.clearForTest()
        AccountFilterFacts.configure(filter, emptySet(), emptySet(), "me")
    }

    @After
    fun tearDown() = AccountFilterFacts.clearForTest()

    private fun shown(text: String) = composeRule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun homeState(): SubshellState {
        ensureWorkManagerInitialized(context)
        return SubshellState(
            repository = FortyPostsRepository(),
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        ).also {
            it.updateAccountFilter(filter)
            it.selectFeedSource(FeedSource.ALL)
        }
    }

    // FEEDFILTERREVIEW01_WHAT_WAS_SHOWN_OUTLIVES_THE_SCREEN_V1
    @Test
    fun aPostSeenBeforeAPostWasOpenedIsStillThereAfterBack() {
        val state = homeState()
        val coordinator = testVideoPlaybackCoordinator(context)
        var homeShown by mutableStateOf(true)
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalVideoPlaybackCoordinator provides coordinator) {
                    if (homeShown) HomeScreen(state = state)
                }
            }
        }
        composeRule.waitUntil(10_000) { shown("All post 1") }

        // A post opens over Home (Home leaves composition); its thread reads the author.
        homeShown = false
        composeRule.waitForIdle()
        AccountFilterFacts.record("author1", newbie)
        AccountFilterFacts.factsArrivedForTest()
        homeShown = true
        composeRule.waitUntil(10_000) { shown("All post 0") }
        assertTrue("seen before the post opened: stays", shown("All post 1"))
    }

    // FEEDFILTERREVIEW01_EVERY_POST_OF_A_GRID_ROW_IS_SEEN_V1
    @Test
    fun theSecondPostOfAGridRowIsSeenToo() {
        val state = homeState()
        state.updatePostLayout(PostLayout.GRID)
        val coordinator = testVideoPlaybackCoordinator(context)
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalVideoPlaybackCoordinator provides coordinator) { HomeScreen(state = state) }
            }
        }
        composeRule.waitUntil(10_000) { shown("All post 1") }
        AccountFilterFacts.record("author1", newbie)
        AccountFilterFacts.factsArrivedForTest()
        composeRule.waitForIdle()
        assertTrue("beside the row's first post on screen: stays", shown("All post 1"))
    }

    private fun showThread(comments: List<Comment>, postAuthor: String? = null, seenBefore: Set<String>? = null): SubshellState {
        ensureWorkManagerInitialized(context)
        val state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        state.updateAccountFilter(filter)
        val first = state.posts.first()
        val post = if (postAuthor != null) first.copy(author = postAuthor) else first
        if (seenBefore != null) state.recordCommentVisit(account.stableId, post.id, seenBefore)
        val coordinator = testVideoPlaybackCoordinator(context)
        composeRule.setContent {
            CompositionLocalProvider(LocalVideoPlaybackCoordinator provides coordinator) {
                PostScreen(
                    post = post,
                    state = state,
                    onBack = {},
                    redditCommentsState = RedditCommentsUiState(
                        accountStableId = state.activeAccountId,
                        postId = post.id,
                        sort = RedditCommentSort.BEST,
                        comments = comments,
                        fullDiscussionLoaded = true,
                    ),
                )
            }
        }
        composeRule.waitForIdle()
        bestEffort { composeRule.onAllNodes(hasScrollToKeyAction()).onFirst().performScrollToKey("comment:t1_a") }
        composeRule.waitForIdle()
        return state
    }

    private fun comment(id: String, author: String, depth: Int = 0, children: List<Comment> = emptyList()) =
        Comment(id = id, author = author, age = "1h", body = "Body $id", score = 1, depth = depth, accent = 0L, children = children)

    // FEEDFILTERREVIEW01_A_REPLY_TO_THE_READERS_POST_IS_A_REPLY_TO_THE_READER_V1
    @Test
    fun aTopLevelCommentOnTheReadersOwnPostStaysOpen() {
        AccountFilterFacts.record("newbie", newbie)
        showThread(listOf(comment("t1_a", "newbie")), postAuthor = "me")
        assertTrue(shown("Body t1_a"))
        assertFalse(shown("folded by your account filter"))
    }

    // FEEDFILTERREVIEW01_THE_READERS_OWN_BRANCH_IS_NEVER_FOLDED_V1
    @Test
    fun theReadersCommentUnderAFilteredOneAndTheReplyToItAreSeen() {
        AccountFilterFacts.record("newbie", newbie)
        AccountFilterFacts.record("other", newbie)
        showThread(
            listOf(
                comment(
                    "t1_a", "newbie",
                    children = listOf(comment("t1_b", "me", depth = 1, children = listOf(comment("t1_c", "other", depth = 2)))),
                ),
            ),
        )
        assertTrue(shown("Body t1_a"))
        assertTrue(shown("Body t1_b"))
        assertTrue(shown("Body t1_c"))
    }

    // FEEDFILTERREVIEW01_THE_COUNT_IS_WHAT_THE_READER_SEES_V1
    @Test
    fun aFilteredCommentWithFilteredRepliesCountsAsOneFoldedRow() {
        AccountFilterFacts.record("newbie", newbie)
        showThread(
            listOf(
                comment("t1_a", "newbie", children = listOf(comment("t1_b", "newbie", depth = 1), comment("t1_c", "newbie", depth = 1))),
            ),
        )
        assertTrue(shown("1 folded by your account filter"))
    }

    // FEEDFILTERREVIEW01_A_SETTING_TURNED_OFF_OPENS_THE_THREAD_V1
    @Test
    fun turningTheFilterOffOpensAThreadStillOnScreen() {
        AccountFilterFacts.record("newbie", newbie)
        val state = showThread(listOf(comment("t1_a", "newbie")))
        assertFalse(shown("Body t1_a"))
        val off = filter.copy(enabled = false)
        AccountFilterFacts.configure(off, emptySet(), emptySet(), "me")
        composeRule.runOnIdle { state.updateAccountFilter(off) }
        composeRule.waitForIdle()
        assertTrue(shown("Body t1_a"))
        assertFalse(shown("Hidden by your account filter"))
    }

    // FEEDFILTERREVIEW01_NEW_REPLIES_UNDER_A_FILTERED_COMMENT_SAY_WHY_V1
    @Test
    fun aNewReplyUnderAFilteredCommentIsShown() {
        AccountFilterFacts.record("newbie", newbie)
        showThread(
            listOf(comment("t1_a", "newbie", children = listOf(comment("t1_n", "someone", depth = 1)))),
            seenBefore = setOf("t1_a"),
        )
        composeRule.waitUntil(5_000) { shown("Body t1_n") }
        assertTrue(shown("Body t1_n"))
    }

    @Test
    fun aNewFilteredReplyLeavesItsFilteredParentFolded() {
        AccountFilterFacts.record("newbie", newbie)
        showThread(
            listOf(comment("t1_a", "newbie", children = listOf(comment("t1_n", "newbie", depth = 1)))),
            seenBefore = setOf("t1_a"),
        )
        composeRule.mainClock.advanceTimeBy(2_000)
        composeRule.waitForIdle()
        assertFalse(shown("Body t1_a"))
        assertFalse(shown("Body t1_n"))
    }
}

/** Forty text posts in All by forty authors. */
private class FortyPostsRepository(
    private val delegate: FakeSubshellRepository = FakeSubshellRepository(),
) : SubshellRepository by delegate {
    private val posts = (0 until 40).map { index ->
        Post("t3_all$index", "elsewhere", "author$index", "1h", "All post $index", score = index, comments = 0, kind = PostKind.TEXT)
    }

    override fun posts(request: RepositoryPageRequest): RepositoryResult<List<Post>> =
        if (request.cursor == null) RepositoryResult.Content(posts, nextCursor = null) else RepositoryResult.Empty()
}
