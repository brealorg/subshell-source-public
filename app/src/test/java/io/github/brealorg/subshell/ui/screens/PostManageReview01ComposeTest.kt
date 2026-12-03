package io.github.brealorg.subshell.ui.screens

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performSemanticsAction
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.PostManageMutationRequest
import io.github.brealorg.subshell.data.account.PostManageOperation
import io.github.brealorg.subshell.data.account.PostManagePhase
import io.github.brealorg.subshell.data.account.PostManageSnapshot
import io.github.brealorg.subshell.data.account.PostManageTarget
import io.github.brealorg.subshell.data.account.PostManageUiState
import io.github.brealorg.subshell.ui.SubshellState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * POSTMANAGEREVIEW01 (review of Manage post, 2026-12-02): a flair list Reddit did not
 * answer says so and reads again; a flair set where readers have no templates can be
 * removed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class PostManageReview01ComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val account = AccountSessionSummary(
        stableId = "reddit:me",
        username = "me",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )
    private val loads = mutableListOf<PostManageTarget>()
    private val sent = mutableListOf<PostManageMutationRequest>()

    private fun show(snapshot: PostManageSnapshot) {
        val state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        val post = state.posts.first().copy(id = "t3_abc123", author = "me")
        val target = PostManageTarget(account.stableId, "t3_abc123", "me", snapshot.community)
        composeRule.setContent {
            PostManageScreen(
                post = post,
                state = state,
                manageState = PostManageUiState(phase = PostManagePhase.IDLE, target = target, snapshot = snapshot),
                onLoad = { loads += it },
                onMutate = { sent += it },
                onAuthorize = {},
                onCancelAuthorization = {},
                onReset = {},
                onClose = {},
            )
        }
        composeRule.waitForIdle()
    }

    private fun snapshot(community: String) = PostManageSnapshot(
        postFullname = "t3_abc123",
        author = "me",
        community = community,
        flairTemplateId = "mod-set",
        flairText = "Solved",
    )

    @Test
    fun anUnreadFlairListSaysSoAndReadsAgain() {
        show(snapshot("kotlin").copy(flairOptionsLoaded = false))

        assertEquals(1, composeRule.onAllNodesWithText("Couldn't load this community's post flairs.").fetchSemanticsNodes().size)
        val opened = loads.size
        composeRule.onNode(hasClickAction() and hasText("Retry")).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("Retry reads the post and its flair list again", opened + 1, loads.size)
    }

    @Test
    fun aFlairSetWhereReadersHaveNoTemplatesCanBeRemoved() {
        show(snapshot("kotlin").copy(flairOptionsLoaded = true, flairOptions = emptyList()))

        composeRule.onNode(hasClickAction() and hasText("Change")).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNode(hasClickAction() and hasText("No flair")).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val request = sent.single()
        assertEquals(PostManageOperation.SET_FLAIR, request.operation)
        assertNull(request.flairTemplateId)
    }
}
