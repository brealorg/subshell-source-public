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
import io.github.brealorg.subshell.ui.ContentFilterType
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

/** REFINE04_A_FILTERED_USER_IS_FOLDED_IN_COMMENTS_V1: the Users list folds comments in a thread. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Refine04UserFilterThreadComposeTest {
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

    @Before
    fun setUp() = AccountFilterFacts.clearForTest()

    @After
    fun tearDown() = AccountFilterFacts.clearForTest()

    private fun comment(id: String, author: String, depth: Int = 0, children: List<Comment> = emptyList()) =
        Comment(id = id, author = author, age = "1h", body = "Body $id", score = 1, depth = depth, accent = 0L, children = children)

    private val comments = listOf(
        comment("t1_a", "Pest", children = listOf(comment("t1_b", "regular", depth = 1))),
        comment("t1_c", "regular"),
        comment("t1_e", "pest", children = listOf(comment("t1_f", "me", depth = 1))),
    )

    private fun show(inComments: Boolean): SubshellState {
        AccountFilterFacts.configure(io.github.brealorg.subshell.ui.AccountFilter(), emptySet(), emptySet(), "me")
        ensureWorkManagerInitialized(context)
        val state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        state.addContentFilter(ContentFilterType.USER, "pest")
        state.updateUsersInComments(inComments)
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
        bestEffort {
            composeRule.onAllNodes(hasScrollToKeyAction()).onFirst().performScrollToKey("comment:t1_a")
        }
        composeRule.waitForIdle()
        return state
    }

    private fun shown(text: String) = composeRule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aFilteredUsersCommentIsFoldedWithItsRepliesAndATapOpensIt() {
        show(inComments = true)
        assertTrue(shown("Hidden by your filters · 1 hidden"))
        assertFalse(shown("Body t1_a"))
        assertFalse("its reply folds with it", shown("Body t1_b"))
        assertTrue(shown("Body t1_c"))
        assertTrue("the reader's own reply keeps its branch open", shown("Body t1_e") && shown("Body t1_f"))
        assertFalse("the account filter's count is not this filter's", shown("folded by your account filter"))

        composeRule.onAllNodes(hasText("Hidden by your filters", substring = true)).onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(shown("Body t1_a"))
        assertTrue(shown("Body t1_b"))
    }

    @Test
    fun withTheSwitchOffNothingIsFolded() {
        show(inComments = false)
        assertTrue(shown("Body t1_a"))
        assertFalse(shown("Hidden by your filters"))
    }
}
