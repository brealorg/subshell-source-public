package io.github.brealorg.subshell.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import io.github.brealorg.subshell.data.account.ModeratorUserManagementUiState
import io.github.brealorg.subshell.data.account.RedditModeratorUserBanRequest
import io.github.brealorg.subshell.data.account.RedditModmailConversation
import io.github.brealorg.subshell.data.moderation.ModeratorSavedResponse
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SAVEDRESPONSES01_EVERY_MODERATOR_MESSAGE_HAS_SAVED_RESPONSES_V1: a Modmail
 * reply and a ban message take a saved response with its placeholders filled,
 * and a reply with text can be saved as one; without the app's saved responses the
 * forms show no such row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SavedResponses01ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val template = ModeratorSavedResponse(
        id = "s1",
        title = "Welcome",
        body = "Hi {{author}}, thanks for writing to r/{{subreddit}}. {{title}}",
        updatedAtEpochMs = 1L,
    )
    private val responses = SavedResponseActions(
        responses = listOf(template),
        onSave = { title, body -> ModeratorSavedResponse(id = "s2", title = title, body = body, updatedAtEpochMs = 2L) },
        onDelete = {},
    )

    private val conversation = RedditModmailConversation(
        id = "abc1",
        communityName = "subshell",
        subject = "Question",
        participantName = "u/someone",
        preview = "Hi",
        lastUpdatedEpochSeconds = 1L,
        unread = false,
        isInternal = false,
        messageCount = 1,
    )

    private fun scrollTo(matcher: SemanticsMatcher) {
        val lists = composeRule.onAllNodes(hasScrollToNodeAction())
        for (index in 0 until lists.fetchSemanticsNodes().size) {
            if (runCatching { lists[index].performScrollToNode(matcher) }.isSuccess) break
        }
        composeRule.waitForIdle()
    }

    private fun click(text: String) {
        val matcher = hasText(text) and hasClickAction()
        scrollTo(matcher)
        composeRule.onAllNodes(matcher).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    private fun fieldText(matcher: SemanticsMatcher): String =
        composeRule.onAllNodes(matcher).onFirst().fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text

    private fun showComposer(provided: SavedResponseActions?) {
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalSavedResponses provides provided) {
                    InboxModmailComposer(
                        conversation = conversation,
                        moderatorUsername = "mod_user",
                        sendInProgress = false,
                        sendOutcomeUnknown = false,
                        sendRevision = 1L,
                        onSend = { _, _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun aModmailReplyTakesASavedResponseFilledIn() {
        showComposer(responses)
        click("Use saved response…")
        click("Welcome")

        // No post in Modmail: {{title}} stays as written.
        assertEquals(
            "Hi someone, thanks for writing to r/subshell. {{title}}",
            fieldText(hasSetTextAction()),
        )
    }

    @Test
    fun aModmailReplyCanBeSavedOnceItHasText() {
        showComposer(responses)
        val save = hasText("Save as response…") and hasClickAction()
        composeRule.onNode(save).assertIsNotEnabled()
        composeRule.onNode(hasSetTextAction()).performTextInput("We'll look at it.")
        composeRule.waitForIdle()
        composeRule.onNode(save).assertIsEnabled()
    }

    @Test
    fun withoutTheAppsSavedResponsesTheRowIsNotShown() {
        showComposer(null)
        assertEquals(0, composeRule.onAllNodesWithText("Use saved response…").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Save as response…").fetchSemanticsNodes().size)
    }

    @Test
    fun aBanMessageTakesASavedResponseFilledIn() {
        val bans = mutableListOf<RedditModeratorUserBanRequest>()
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(
                    LocalModeratorUserManagement provides ModeratorUserManagementEntryPoints(),
                    LocalSavedResponses provides responses,
                ) {
                    ModeratorUserManagementDialog(
                        accountStableId = "reddit:me",
                        activeUsername = "me",
                        state = ModeratorUserManagementUiState(
                            visible = true,
                            accountStableId = "reddit:me",
                            communityName = "subshell",
                            loaded = true,
                        ),
                        onRefresh = {},
                        onAppend = {},
                        onMutate = { bans += it },
                        onAuthorize = {},
                        onDismiss = {},
                        embeddedInModToolsWorkspace = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        click("Ban user")
        val username = hasSetTextAction() and hasText("Username", substring = true)
        scrollTo(username)
        composeRule.onAllNodes(username).onFirst().performTextInput("target_user")
        composeRule.waitForIdle()
        click("Use saved response…")
        click("Welcome")
        click("Confirm ban")

        assertEquals(
            "Hi target_user, thanks for writing to r/subshell. {{title}}",
            bans.single().messageToUser,
        )
    }
}
