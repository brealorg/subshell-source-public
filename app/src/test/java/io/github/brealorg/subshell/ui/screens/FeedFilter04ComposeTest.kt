package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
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
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FEEDFILTER04_*: what the reader sees of the account filter's loose ends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class FeedFilter04ComposeTest {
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

    // FEEDFILTER04_A_POST_ON_SCREEN_IS_NEVER_HIDDEN_LATER_V1
    @Test
    fun factsArrivingLateNeverTakeAPostOffTheScreenButHideOneNotReached() {
        ensureWorkManagerInitialized(context)
        val state = SubshellState(
            repository = AllPostsRepository(),
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        state.updateAccountFilter(filter)
        state.selectFeedSource(FeedSource.ALL)
        val coordinator = testVideoPlaybackCoordinator(context)
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalVideoPlaybackCoordinator provides coordinator) { HomeScreen(state = state) }
            }
        }
        composeRule.waitUntil(10_000) { shown("All post 0") }
        assertTrue(shown("All post 1"))

        // The lookup for the page failed; the facts come with a later page.
        AccountFilterFacts.record("author1", newbie)
        AccountFilterFacts.record("author30", newbie)
        AccountFilterFacts.factsArrivedForTest()
        composeRule.waitForIdle()
        assertTrue("on screen before: stays", shown("All post 1"))

        composeRule.onAllNodes(hasScrollToKeyAction()).onFirst().performScrollToKey("t3_all31")
        composeRule.waitForIdle()
        assertTrue(shown("All post 31"))
        assertFalse("not reached yet: hidden", shown("All post 30"))
    }

    private fun showThread(comments: List<Comment>) {
        ensureWorkManagerInitialized(context)
        val state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        val post = state.posts.first()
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
    }

    private fun comment(id: String, author: String, depth: Int = 0, children: List<Comment> = emptyList()) =
        Comment(id = id, author = author, age = "1h", body = "Body $id", score = 1, depth = depth, accent = 0L, children = children)

    // FEEDFILTER04_A_REPLY_TO_THE_READER_IS_NEVER_FOLDED_V1 + FEEDFILTER04_THE_THREAD_SAYS_HOW_MANY_ARE_FOLDED_V1
    @Test
    fun aReplyToTheReaderStaysOpenAndTheThreadCountsWhatIsFolded() {
        AccountFilterFacts.record("newbie", newbie)
        showThread(
            listOf(
                comment("t1_a", "me", children = listOf(comment("t1_b", "newbie", depth = 1))),
                comment("t1_c", "newbie"),
                comment("t1_d", "someone", children = listOf(comment("t1_e", "newbie", depth = 1))),
            ),
        )
        assertTrue("a reply to the reader is open", shown("Body t1_b"))
        assertFalse(shown("Body t1_c"))
        assertFalse(shown("Body t1_e"))
        assertTrue(shown("2 folded by your account filter"))

        // TalkBack: the folded row says what a tap does.
        val row = composeRule.onAllNodes(hasText("Hidden by your account filter", substring = true)).onFirst().fetchSemanticsNode()
        val click = generateSequence(row) { it.parent }.firstNotNullOf { it.config.getOrElseNullable(SemanticsActions.OnClick) { null } }
        assertEquals("Expand comment", click.label)
    }

    @Test
    fun withNothingFoldedThereIsNoCount() {
        showThread(listOf(comment("t1_a", "someone")))
        assertTrue(shown("Body t1_a"))
        assertFalse(shown("folded by your account filter"))
    }
}

/** Forty text posts in All by forty authors. */
private class AllPostsRepository(
    private val delegate: FakeSubshellRepository = FakeSubshellRepository(),
) : SubshellRepository by delegate {
    private val posts = (0 until 40).map { index ->
        Post("t3_all$index", "elsewhere", "author$index", "1h", "All post $index", score = index, comments = 0, kind = PostKind.TEXT)
    }

    override fun posts(request: RepositoryPageRequest): RepositoryResult<List<Post>> =
        if (request.cursor == null) RepositoryResult.Content(posts, nextCursor = null) else RepositoryResult.Empty()
}
