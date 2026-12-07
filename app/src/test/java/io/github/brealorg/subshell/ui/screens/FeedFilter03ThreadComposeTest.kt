package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.accountfilter.AccountFilterFacts
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.RedditCommentsUiState
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.ui.AccountFilter
import io.github.brealorg.subshell.ui.AuthorFacts
import io.github.brealorg.subshell.ui.SubshellState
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

/**
 * FEEDFILTER03_COMMENTS_OUTSIDE_THE_LIMITS_ARE_FOLDED_V1: a comment from an account outside
 * the limits is folded with its replies and says why; a tap opens it; the post's author
 * and other comments stay open; with the switch off nothing is folded.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class FeedFilter03ThreadComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = AccountSessionSummary(
        stableId = "reddit:test",
        username = "me",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )
    private val newbie = AuthorFacts(commentKarma = 2, postKarma = 1, createdEpochSeconds = 1_500_000_000L)

    @Before
    fun setUp() {
        AccountFilterFacts.clearForTest()
        AccountFilterFacts.record("newbie", newbie)
        AccountFilterFacts.record("newop", newbie)
        AccountFilterFacts.record("regular", newbie.copy(commentKarma = 5_000))
    }

    @After
    fun tearDown() = AccountFilterFacts.clearForTest()

    private fun comment(id: String, author: String, depth: Int = 0, children: List<Comment> = emptyList(), op: Boolean = false) =
        Comment(id = id, author = author, age = "1h", body = "Body $id", score = 1, depth = depth, accent = 0L, children = children, isOp = op)

    private val comments = listOf(
        comment("t1_a", "newbie", children = listOf(comment("t1_b", "regular", depth = 1))),
        comment("t1_c", "regular"),
        comment("t1_d", "newop", op = true),
    )

    private val shownComments = mutableStateOf(comments)

    private fun show(filter: AccountFilter) {
        AccountFilterFacts.configure(filter, emptySet(), emptySet(), "me")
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
                        comments = shownComments.value,
                        fullDiscussionLoaded = true,
                    ),
                )
            }
        }
        composeRule.waitForIdle()
        bestEffort {
            composeRule.onAllNodes(hasScrollToKeyAction()).onFirst().performScrollToKey("comment:t1_a")
        }
        composeRule.waitForIdle()
    }

    private fun shown(text: String) = composeRule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aFilteredCommentIsFoldedWithItsRepliesAndATapOpensIt() {
        show(AccountFilter(enabled = true, minCommentKarma = 100, minAccountAgeDays = 0, inComments = true))
        assertTrue(shown("Hidden by your account filter · 1 hidden"))
        assertFalse(shown("Body t1_a"))
        assertFalse("its reply folds with it", shown("Body t1_b"))
        assertTrue(shown("Body t1_c"))
        assertTrue("the post's author is never folded", shown("Body t1_d"))

        composeRule.onAllNodes(hasText("Hidden by your account filter", substring = true)).onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(shown("Body t1_a"))
        assertTrue(shown("Body t1_b"))
        assertFalse(shown("Hidden by your account filter"))
    }

    @Test
    fun aCommentAlreadyShownNeverFoldsWhenItsFactsArriveLater() {
        show(AccountFilter(enabled = true, minCommentKarma = 100, minAccountAgeDays = 0, inComments = true))
        assertTrue(shown("Body t1_c"))
        // Facts about "regular" change to below the limit, and the thread grows.
        AccountFilterFacts.record("regular", newbie)
        shownComments.value = comments + comment("t1_e", "regular")
        composeRule.waitForIdle()
        assertTrue("shown before: stays open", shown("Body t1_c"))
        assertFalse("new on screen with the facts known: folded", shown("Body t1_e"))
    }

    @Test
    fun withTheCommentSwitchOffNothingIsFolded() {
        show(AccountFilter(enabled = true, minCommentKarma = 100, minAccountAgeDays = 0, inComments = false))
        assertTrue(shown("Body t1_a"))
        assertTrue(shown("Body t1_b"))
        assertFalse(shown("Hidden by your account filter"))
    }
}
