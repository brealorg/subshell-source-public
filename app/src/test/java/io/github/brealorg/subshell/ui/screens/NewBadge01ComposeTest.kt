package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.RedditCommentsUiState
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.ui.SubshellState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * NEWBADGE01 (Pixel 6 phone round 2026-12-21): "1 new" in a 538-comment thread did nothing when
 * tapped. The badge counts new comments Reddit listed in a reply node that is not loaded yet; the
 * step looked only among loaded comments. A tap now loads that node, as find does, and goes to
 * the comment when it arrives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class NewBadge01ComposeTest {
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

    private fun comment(id: String, body: String) = Comment(
        id = id,
        author = "someone",
        age = "1h",
        body = body,
        score = 1,
        depth = 0,
        accent = 0xFF336699,
    )

    private fun more(id: String, childIds: List<String>) = Comment(
        id = id,
        author = "",
        age = "",
        body = "",
        score = 0,
        depth = 0,
        accent = 0L,
        moreChildIds = childIds,
        moreCount = childIds.size,
    )

    private fun count(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun aNewCommentInAnUnloadedNodeStandsAtTheNodesPlace() {
        val node = more("more_mid", listOf("x1", "t1_x2", "old"))
        val thread = listOf(comment("t1_a", "a"), node, comment("t1_b", "b"))
        val targets = newCommentStepTargets(thread, setOf("t1_b", "t1_x2", "t1_x1", "t1_a"))
        assertEquals(listOf("t1_a", "t1_x1", "t1_x2", "t1_b"), targets.map { it.id })
        assertEquals(listOf(null, "more_mid", "more_mid", null), targets.map { it.holder?.id })
    }

    // NEWBADGE01_THE_BADGE_LOADS_A_NEW_COMMENT_THAT_IS_NOT_LOADED_V1
    @Test
    fun aTapLoadsTheNodeThatHoldsTheNewCommentAndGoesToIt() {
        ensureWorkManagerInitialized(context)
        val state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
            initialOpenKeyboardOnSearch = false,
        )
        val post = SampleData.posts.first().copy(id = "t3_badge", comments = 42)
        // Forty comments seen at the last visit, then a node Reddit lists with one old and one new
        // id, well below the screen: nothing loads it without scrolling.
        val loaded = (1..40).map { index -> comment("t1_c$index", "comment number $index\n\nwith a second line") }
        state.recordCommentVisit(account.stableId, post.id, loaded.map { it.id }.toSet() + "t1_old")
        var comments by mutableStateOf(
            RedditCommentsUiState(
                accountStableId = account.stableId,
                postId = post.id,
                comments = loaded + more("more_end", listOf("old", "fresh")),
                fullDiscussionLoaded = true,
                contentRevision = 1L,
            ),
        )
        val loadRequests = mutableListOf<String>()
        val coordinator = testVideoPlaybackCoordinator(context)
        composeRule.setContent {
            CompositionLocalProvider(LocalVideoPlaybackCoordinator provides coordinator) {
                PostScreen(
                    post = post,
                    state = state,
                    onBack = {},
                    redditCommentsState = comments,
                    onLoadMoreRedditComments = { _, _, _, nodeId ->
                        loadRequests += nodeId
                        comments = comments.copy(loadingMoreNodeId = nodeId)
                        true
                    },
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, count("1 new"))
        assertTrue("loaded before the tap: $loadRequests", loadRequests.isEmpty())

        composeRule.onNodeWithText("1 new").performClick()
        composeRule.waitUntil(5_000) { loadRequests.isNotEmpty() }
        assertEquals(listOf("more_end"), loadRequests)

        // Reddit answers with the two replies; the new one is gone to.
        comments = comments.copy(
            comments = loaded + comment("t1_old", "an old reply") + comment("t1_fresh", "the fresh reply"),
            loadingMoreNodeId = null,
            contentRevision = 2L,
        )
        composeRule.waitUntil(5_000) { count("the fresh reply") == 1 }
        assertEquals("still one new: loading did not make it old", 1, count("1 new"))
        composeRule.onNodeWithText("the fresh reply").assertExistsOnScreen()
        assertEquals(listOf("more_end"), loadRequests)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsOnScreen() {
        val bounds = fetchSemanticsNode().boundsInRoot
        val root = composeRule.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().first().boundsInRoot
        assertTrue("on screen: $bounds in $root", bounds.top >= root.top && bounds.bottom <= root.bottom && bounds.height > 0f)
    }
}
