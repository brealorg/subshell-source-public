package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.RedditAccountHistoryKind
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.CommentTargetLookup
import io.github.brealorg.subshell.data.account.RedditAccountHistoryUiState
import io.github.brealorg.subshell.data.account.RedditModerationUiState
import io.github.brealorg.subshell.data.account.RedditModeratorQueueItem
import io.github.brealorg.subshell.data.account.RedditModeratorQueueKind
import io.github.brealorg.subshell.data.redditAccountHistoryQueryKey
import io.github.brealorg.subshell.export.RedditDataExportStatus
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.ProfileCommentFixture
import io.github.brealorg.subshell.model.ThreadPlacement
import io.github.brealorg.subshell.ui.components.LocalModeratorQuickActions
import io.github.brealorg.subshell.ui.components.ModeratorQuickActionsEntryPoints
import io.github.brealorg.subshell.ui.error.CommunityFeedTrayRetry
import io.github.brealorg.subshell.ui.error.CommunityForbiddenReason
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.error.communityFeedTrayRetry
import io.github.brealorg.subshell.ui.screens.InboxScreen
import io.github.brealorg.subshell.ui.screens.RedditDataExportRow
import io.github.brealorg.subshell.ui.screens.UserProfileScreen
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** REFINE05 review fixes (code review of 20a9fd25..07f70b66, 2026-12-21). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Refine05ReviewFixesTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = AccountSessionSummary(
        stableId = "reddit:test",
        username = "me_user",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )

    private fun shown(text: String) =
        composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    private fun state() = SubshellState(
        initialAccountSessions = listOf(account),
        initialActiveAccountId = account.stableId,
        initialInteractionSideConfigured = true,
    )

    // 1
    @Test
    fun aStopDialogTheStatusTookAwayDoesNotComeBackAtTheNextRun() {
        val status = mutableStateOf<RedditDataExportStatus?>(RedditDataExportStatus.Running(done = 2, total = 11))
        composeRule.setContent {
            SubshellTheme {
                RedditDataExportRow(status = status.value, onExport = {}, onStop = {}, onOpenDownloads = {})
            }
        }
        composeRule.onAllNodes(hasText("Export your Reddit data") and hasClickAction()).onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, shown("Stop the export?"))

        status.value = RedditDataExportStatus.Saved("Downloads/subshell/x.zip", items = 3, incompleteLists = 0)
        composeRule.waitForIdle()
        assertEquals(0, shown("Stop the export?"))
        status.value = RedditDataExportStatus.Waiting
        composeRule.waitForIdle()
        assertEquals("nobody asked to stop this run", 0, shown("Stop the export?"))
    }

    // 2
    @Test
    fun aFailedNextPageIsRetriedNotSearchedOrOptedIn() {
        assertEquals(CommunityFeedTrayRetry.LOAD_NEXT_PAGE, communityFeedTrayRetry(CommunityForbiddenReason.NOT_FOUND, appendFailed = true))
        assertEquals(CommunityFeedTrayRetry.LOAD_NEXT_PAGE, communityFeedTrayRetry(CommunityForbiddenReason.QUARANTINED, appendFailed = true))
        assertEquals(CommunityFeedTrayRetry.SEARCH_COMMUNITIES, communityFeedTrayRetry(CommunityForbiddenReason.NOT_FOUND, appendFailed = false))
        assertEquals(CommunityFeedTrayRetry.VIEW_QUARANTINED, communityFeedTrayRetry(CommunityForbiddenReason.QUARANTINED, appendFailed = false))
        assertEquals(CommunityFeedTrayRetry.REFRESH, communityFeedTrayRetry(null, appendFailed = false))
    }

    // 3
    @Test
    fun aFailedReadOfACommentsPostDoesNotSayThePostIsGone() {
        ensureWorkManagerInitialized(context)
        val state = state()
        state.selectUserProfileTab("me_user", 1)
        val history = RedditAccountHistoryUiState(
            accountStableId = account.stableId,
            username = "me_user",
            kind = RedditAccountHistoryKind.COMMENTS,
            queryKey = redditAccountHistoryQueryKey(account.stableId, "me_user", RedditAccountHistoryKind.COMMENTS),
            comments = listOf(
                ProfileCommentFixture(
                    id = "t1_c",
                    author = "me_user",
                    postId = "t3_p",
                    age = "1h",
                    body = "A comment read offline",
                    score = 1,
                    placement = ThreadPlacement.TOP,
                    community = "kotlin",
                    postTitle = "Some post",
                ),
            ),
            loaded = true,
        )
        val notices = ViewportErrorHostState()
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalViewportErrorHostState provides notices) {
                    UserProfileScreen(
                        username = "me_user",
                        state = state,
                        redditAccountHistoryState = history,
                        onResolveRedditProfileCommentTarget = { _, _, _, onResolved -> onResolved(CommentTargetLookup.Failed) },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("A comment read offline", substring = true).onFirst().performClick()
        composeRule.waitForIdle()
        assertNull(notices.currentRequest)
    }

    // 5
    private fun showQueue(resolved: Post?): Pair<SubshellState, () -> (() -> Unit)?> =
        showQueue(resolve = { onResolved -> onResolved(resolved) })

    private fun showQueue(
        resolve: ((Post?) -> Unit) -> Unit,
        openFirst: Boolean = false,
    ): Pair<SubshellState, () -> (() -> Unit)?> {
        ensureWorkManagerInitialized(context)
        val state = state()
        var changeFlair: (() -> Unit)? = null
        val entries = ModeratorQuickActionsEntryPoints(
            canModerate = { true },
            moderate = { _, _ -> },
            requestRemoval = { _, _ -> },
            openSheet = { _, flair, _, _ -> changeFlair = flair },
        )
        val item = RedditModeratorQueueItem(
            fullname = "t3_post123",
            kind = RedditModeratorQueueKind.POST,
            communityName = "subshell",
            author = "someone",
            summary = "Reported post123",
            permalink = "/r/subshell/comments/post123/a_title/",
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalModeratorQuickActions provides entries) {
                InboxScreen(
                    state = state,
                    redditModerationState = RedditModerationUiState(
                        accountStableId = account.stableId,
                        moderatedCommunities = setOf("subshell"),
                        directoryLoaded = true,
                        queueCommunityName = "mod",
                        queueItems = listOf(item),
                        queueLoaded = true,
                    ),
                    onResolveRedditModerationTarget = { _, _, onResolved -> resolve(onResolved) },
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onAllNodes(
            hasText("Mod") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab),
        ).onFirst().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        if (openFirst) {
            composeRule.onAllNodes(hasText("Reported post123") and hasClickAction()).onFirst()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
        }
        composeRule.onAllNodes(hasContentDescription("More moderator actions")).onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        return state to { changeFlair }
    }

    @Test
    fun changeFlairOnAPostThatCannotBeReadLeavesNoRequestBehind() {
        val (state, flair) = showQueue(resolved = null)
        val change = flair()
        assertTrue("the queue sheet offers Change flair", change != null)
        composeRule.runOnIdle { change?.invoke() }
        composeRule.waitForIdle()
        assertFalse(state.consumePostManageRequest("t3_post123"))
    }

    // REFINE05_A_FLAIR_REQUEST_DURING_AN_OPEN_IS_KEPT_V1 (review 2026-12-22)
    @Test
    fun changeFlairWhileTheSamePostIsOpeningIsKept() {
        var answer: ((Post?) -> Unit)? = null
        val (state, flair) = showQueue(resolve = { answer = it }, openFirst = true)
        assertTrue("the open is under way", answer != null)
        composeRule.runOnIdle { flair()?.invoke() }
        composeRule.waitForIdle()
        assertFalse(state.consumePostManageRequest("t3_post123"))
        composeRule.runOnIdle { answer?.invoke(SampleData.posts.first().copy(id = "post123", community = "subshell")) }
        composeRule.waitForIdle()
        assertTrue(state.consumePostManageRequest("t3_post123"))
    }

    @Test
    fun changeFlairOnAPostThatResolvesAsksForTheSheet() {
        val (state, flair) = showQueue(resolved = SampleData.posts.first().copy(id = "post123", community = "subshell"))
        composeRule.runOnIdle { flair()?.invoke() }
        composeRule.waitForIdle()
        assertTrue(state.postManageRequestedAsModerator)
        assertTrue(state.consumePostManageRequest("t3_post123"))
    }
}
