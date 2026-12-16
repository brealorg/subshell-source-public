package io.github.brealorg.subshell.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import io.github.brealorg.subshell.data.account.ModeratorUserManagementFailureSection
import io.github.brealorg.subshell.data.account.ModeratorUserManagementUiState
import io.github.brealorg.subshell.data.account.RedditApprovedUser
import io.github.brealorg.subshell.data.account.RedditBannedUser
import io.github.brealorg.subshell.data.account.RedditMutedUser
import io.github.brealorg.subshell.data.account.RedditPeopleSearchUiState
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
 * REFINE01_MOD_USER_LISTS_PAGE_ON_THEIR_OWN_V1: the banned, muted and approved lists load their
 * next page when their end is reached, each its own; only a failed page asks for a tap (Retry).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Refine01ModUserListsComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val events = mutableListOf<String>()

    private val state = ModeratorUserManagementUiState(
        visible = true,
        accountStableId = ACCOUNT,
        communityName = "subshell",
        bannedUsers = listOf(RedditBannedUser("spammer")),
        nextCursor = "banned-2",
        loaded = true,
        mutedUsers = listOf(RedditMutedUser("noisy")),
        mutedNextCursor = "muted-2",
        mutedLoaded = true,
        approvedUsers = listOf(RedditApprovedUser("friendly")),
        approvedNextCursor = "approved-2",
        approvedLoaded = true,
    )

    private fun show(shown: ModeratorUserManagementUiState) = show(mutableStateOf(shown))

    private fun show(shown: androidx.compose.runtime.State<ModeratorUserManagementUiState>) {
        val search = ModeratorUserManagementEntryPoints(peopleSearchState = { RedditPeopleSearchUiState() }, searchPeople = {})
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalModeratorUserManagement provides search) {
                    ModeratorUserManagementDialog(
                        accountStableId = ACCOUNT,
                        activeUsername = "me",
                        state = shown.value,
                        onRefresh = {},
                        onAppend = { events += "banned" },
                        onAppendMuted = { events += "muted" },
                        onAppendApproved = { events += "approved" },
                        onMutate = {},
                        onAuthorize = {},
                        onDismiss = {},
                        embeddedInModToolsWorkspace = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun click(matcher: SemanticsMatcher) {
        val lists = composeRule.onAllNodes(hasScrollToNodeAction())
        for (index in 0 until lists.fetchSemanticsNodes().size) {
            if (runCatching { lists[index].performScrollToNode(matcher) }.isSuccess) break
        }
        composeRule.onAllNodes(matcher).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    @Test
    fun eachListLoadsItsOwnNextPageWithoutATap() {
        show(state)
        assertEquals(listOf("banned"), events)
        click(hasText("Muted") and hasClickAction())
        click(hasText("Approved") and hasClickAction())
        assertEquals(listOf("banned", "muted", "approved"), events)
        assertEquals(0, composeRule.onAllNodesWithText("Load more").fetchSemanticsNodes().size)
    }

    @Test
    fun aFailedPageWaitsForRetry() {
        show(
            state.copy(
                failureSection = ModeratorUserManagementFailureSection.BANNED,
                failedPageSection = ModeratorUserManagementFailureSection.BANNED,
            ),
        )
        assertEquals(emptyList<String>(), events)
        click(hasText("Retry") and hasClickAction())
        assertEquals(listOf("banned"), events)
    }

    /** MODLISTREVIEW01_ONLY_A_FAILED_PAGE_STOPS_THE_PAGING_V1 */
    @Test
    fun aFailedBanIsNotAFailedPage() {
        show(state.copy(failureSection = ModeratorUserManagementFailureSection.BANNED))
        assertEquals(listOf("banned"), events)
        assertEquals(0, composeRule.onAllNodesWithText("Retry").fetchSemanticsNodes().size)
    }

    /** MODLISTREVIEW01_THE_NEXT_PAGE_IS_ASKED_FOR_WHEN_A_LOAD_ENDS_V1 */
    @Test
    fun aLoadThatEndsOnTheSameCursorAsksForTheNextPage() {
        val shown = mutableStateOf(state.copy(loading = true))
        show(shown)
        assertEquals(emptyList<String>(), events)
        composeRule.runOnIdle { shown.value = state.copy(loading = false) }
        composeRule.waitForIdle()
        assertEquals(listOf("banned"), events)
    }

    private companion object {
        const val ACCOUNT = "reddit:me"
    }
}
