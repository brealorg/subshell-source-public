package io.github.brealorg.subshell.ui.components

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import io.github.brealorg.subshell.data.account.ModeratorReportTarget
import io.github.brealorg.subshell.data.account.RedditModeratorActionRequest
import io.github.brealorg.subshell.data.account.RedditModeratorActionUiState
import io.github.brealorg.subshell.data.account.RedditModeratorQueueItem
import io.github.brealorg.subshell.data.account.RedditModeratorQueueItemDetails
import io.github.brealorg.subshell.data.account.RedditModeratorQueueKind
import io.github.brealorg.subshell.data.account.RedditRemovalReason
import io.github.brealorg.subshell.data.account.RedditRemovalReasonPhase
import io.github.brealorg.subshell.data.account.RedditRemovalReasonUiState
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * REMOVALFILL01_A_REASONS_PLACEHOLDERS_ARE_FILLED_IN_THE_MESSAGE_V1: in the real
 * remove form, a reason's placeholders show filled in the reason list and the
 * remove sends the filled message, from the queue card's Remove and from the
 * Moderate sheet its ⋮ opens.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class RemovalFill01ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val account = "reddit:mod"
    private val post = RedditModeratorQueueItem(
        fullname = "t3_abc123",
        kind = RedditModeratorQueueKind.POST,
        communityName = "subshell",
        author = "someone",
        summary = "A reported post",
    )
    private val comment = RedditModeratorQueueItem(
        fullname = "t1_def456",
        kind = RedditModeratorQueueKind.COMMENT,
        communityName = "subshell",
        author = "commenter",
        summary = "A reported comment",
        details = RedditModeratorQueueItemDetails(linkTitle = "The thread"),
    )
    private val reasons = RedditRemovalReasonUiState(
        phase = RedditRemovalReasonPhase.LOADED,
        accountStableId = account,
        communityName = "subshell",
        reasons = listOf(
            RedditRemovalReason(
                id = "r1",
                title = "Low effort",
                message = "Hi, {{author}}. Your {content_type} on \"{content_title}\" was removed.",
            ),
        ),
    )

    private fun show(item: RedditModeratorQueueItem, onModerate: (RedditModeratorActionRequest) -> Unit) {
        composeRule.setContent {
            SubshellTheme {
                ModeratorQuickActionsHarness(
                    accountStableId = account,
                    actionState = RedditModeratorActionUiState(),
                    onModerate = onModerate,
                    notices = null,
                    removalReasonState = reasons,
                ) {
                    InboxModeratorQueueItemCard(
                        item = item,
                        actionUiState = RedditModeratorActionUiState(),
                        onOpen = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun pickAndSend() {
        composeRule.onNodeWithText("Low effort").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Remove and send").performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun theQueueCardsRemoveSendsTheFilledMessage() {
        var moderated: RedditModeratorActionRequest? = null
        show(post, onModerate = { moderated = it })
        composeRule.onAllNodes(hasText("Remove") and hasClickAction()).onFirst().performClick()
        composeRule.waitForIdle()

        val filled = "Hi, someone. Your post on \"A reported post\" was removed."
        assertTrue(composeRule.onAllNodesWithText(filled).fetchSemanticsNodes().isNotEmpty())
        assertEquals(0, composeRule.onAllNodesWithText("{{author}}", substring = true).fetchSemanticsNodes().size)
        pickAndSend()

        assertEquals(filled, moderated?.removalMessage?.body)
    }

    @Test
    fun theSheetsRemoveNamesACommentAndItsThread() {
        var moderated: RedditModeratorActionRequest? = null
        // The sheet as a ⋮ menu or a queue card's ⋮ opens it: target, author, post title.
        val quickActions = ModeratorQuickActionsState()
        composeRule.setContent {
            SubshellTheme {
                ModeratorQuickActionsHarness(
                    accountStableId = account,
                    actionState = RedditModeratorActionUiState(),
                    onModerate = { moderated = it },
                    notices = null,
                    removalReasonState = reasons,
                    quickActions = quickActions,
                ) {}
            }
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            quickActions.sheetAuthor = comment.author
            quickActions.sheetPostTitle = comment.removalSubject().postTitle
            quickActions.sheetTarget = ModeratorReportTarget(
                fullname = comment.fullname,
                communityName = comment.communityName,
                postFullname = "t3_abc123",
            )
        }
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasText("Remove…") and hasClickAction()).onFirst().performClick()
        composeRule.waitForIdle()
        pickAndSend()

        assertEquals(
            "Hi, commenter. Your comment on \"The thread\" was removed.",
            moderated?.removalMessage?.body,
        )
    }
}
