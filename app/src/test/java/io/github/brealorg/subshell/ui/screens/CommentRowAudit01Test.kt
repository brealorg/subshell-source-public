package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.RedditCommentsUiState
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.continueThreadNode
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.UiText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** COMMENTROWAUDIT01 (code review of the comment rows, 2026-11-30). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class CommentRowAudit01Test {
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

    private fun comment(id: String, author: String, children: List<Comment> = emptyList(), isOp: Boolean = false, isModerator: Boolean = false) =
        Comment(
            id = id, author = author, age = "1h", body = "Body $id", score = 1, depth = 0, accent = 0L,
            children = children, isOp = isOp, isModerator = isModerator,
        )

    private fun show(comments: List<Comment>): SubshellState {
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
        bestEffort {
            composeRule.onAllNodes(hasScrollToKeyAction()).onFirst().performScrollToKey("comment:${comments.first().id}")
        }
        composeRule.waitForIdle()
        return state
    }

    private fun shown(text: String) =
        composeRule.onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size

    // COMMENTROWAUDIT01_COMMENT_BADGES_ARE_IN_THE_APPS_LANGUAGE_V1
    @Config(qualifiers = "nb-w411dp-h891dp")
    @Test
    fun badgesComeFromResources() {
        show(listOf(comment("t1_a", "someone", isOp = true, isModerator = true)))
        assertTrue(shown(context.getString(R.string.comment_badge_op)) >= 1)
        assertTrue(shown(context.getString(R.string.feed_label_mod)) >= 1)
        assertEquals("NY", context.getString(R.string.comment_badge_new))
    }

    // COMMENTROWAUDIT01_EACH_COUNT_HAS_ITS_OWN_GRAMMAR_V1
    @Config(qualifiers = "b+es+419-w411dp-h891dp")
    @Test
    fun eachNumberPicksItsOwnForm() {
        val resources = context.resources
        val line = context.getString(
            R.string.join_middot,
            resources.getQuantityString(R.plurals.comment_new_replies, 1, 1),
            resources.getQuantityString(R.plurals.comment_replies_hidden, 1, 1),
        )
        assertEquals("1 respuesta nueva · 1 oculta", line)
    }

    // COMMENTROWAUDIT01_A_CONTINUED_THREAD_COUNTS_AS_REPLIES_V1
    @Test
    fun aCollapsedCommentWithAContinuedThreadSaysItHasReplies() {
        val parent = comment("t1_p", "someone", children = listOf(continueThreadNode("t1_p", depth = 1, accent = 0L)))
        show(listOf(parent))
        composeRule.onAllNodes(hasContentDescription("Collapse thread") and hasClickAction()).onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(shown("1 reply hidden") >= 1)
    }

    // COMMENTROWAUDIT01_TALKBACK_SAYS_WHAT_A_TAP_DOES_V1
    @Test
    fun theHeaderSaysItCollapses() {
        show(listOf(comment("t1_h", "someone")))
        val labels = composeRule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .fetchSemanticsNodes()
            .mapNotNull { node -> node.config.getOrNull(SemanticsActions.OnClick)?.label }
        assertTrue("a header tap is labelled: $labels", labels.count { it == "Collapse thread" } >= 1)
    }

    // COMMENTROWAUDIT01_AN_UNKNOWN_AUTHOR_IS_NOT_A_NAME_V1
    @Test
    fun anUnsentReplyWithoutAnAuthorIsNotToUUnknown() {
        val draft = io.github.brealorg.subshell.ui.CommentComposerDraft(
            target = io.github.brealorg.subshell.ui.CommentReplyTarget(
                postId = "t3_post",
                parentCommentId = "parent",
                parentFullname = "t1_parent",
                parentAuthor = null,
            ),
            body = "hello",
            accountStableId = account.stableId,
        )
        val text = unsentCommentDraftConflictText(draft, currentPostId = "t3_post", writtenWithAnotherAccount = false)
        assertEquals(UiText.Resource(R.string.scr_unsent_reply_to_comment), text)
    }
}
