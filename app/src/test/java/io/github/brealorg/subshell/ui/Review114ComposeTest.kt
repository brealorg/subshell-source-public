package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.RedditModerationUiState
import io.github.brealorg.subshell.data.account.RedditSubscriptionsUiState
import io.github.brealorg.subshell.data.diagnostics.DetailedLogExpiry
import io.github.brealorg.subshell.data.diagnostics.DetailedLogSummary
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.ui.app.AccountScopedEffects
import io.github.brealorg.subshell.ui.app.FeedEntryPoints
import io.github.brealorg.subshell.ui.app.ModerationQueueEntryPoints
import io.github.brealorg.subshell.ui.app.ModeratorToolsEntryPoints
import io.github.brealorg.subshell.ui.app.ModmailEntryPoints
import io.github.brealorg.subshell.ui.screens.DetailedLogShareDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Review of everything since 1.0.14 (2026-12-18): REVIEW114_THE_PREVIEW_LAYS_OUT_ONLY_WHAT_IS_ON_SCREEN_V1,
 * REVIEW114_A_RECREATION_IS_NOT_A_RETURN_V1 and REVIEW114_A_DAYS_LOG_GOES_WHEN_ITS_DAY_ENDS_V1.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Review114ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()

    // REVIEW114_THE_PREVIEW_LAYS_OUT_ONLY_WHAT_IS_ON_SCREEN_V1
    @Test
    fun aLongLogIsShownLineByLineAndOnlyWhatIsOnScreenIsLaidOut() {
        val text = (0 until 5_000).joinToString("\n") { "  url: https://v.redd.it/line$it/DASH_720.mp4" }
        composeRule.setContent {
            DetailedLogShareDialog(
                summary = DetailedLogSummary(entries = 5_000, addresses = 5_000, communities = 0, postIds = 0, traces = 0),
                text = text,
                onShare = {},
                onDismiss = {},
            )
        }
        composeRule.onNode(hasClickAction() and hasText("Show what is sent")).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val first = composeRule.onAllNodes(hasText("line0/", substring = true)).fetchSemanticsNodes()
        val last = composeRule.onAllNodes(hasText("line4999/", substring = true)).fetchSemanticsNodes()
        assertEquals("the first line is shown on its own", 1, first.size)
        assertEquals("the first line's node holds that line only", "  url: https://v.redd.it/line0/DASH_720.mp4", first.single().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text)
        assertEquals("the last line is not laid out until it is scrolled to", 0, last.size)
    }

    // REVIEW114_A_RECREATION_IS_NOT_A_RETURN_V1
    @Test
    fun aModeratorsRecreationSendsNoForcedQueueReadAndNoModmailCountRead() {
        ensureWorkManagerInitialized(context)
        val alice = AccountSessionSummary(
            stableId = "reddit:alice",
            username = "alice",
            source = AccountSessionSource.AUTHENTICATED,
            state = AccountSessionState.CONNECTED,
            providerLabel = "Reddit",
        )
        val state = SubshellState(initialAccountSessions = listOf(alice), initialActiveAccountId = alice.stableId)
        val moderation = RedditModerationUiState(
            accountStableId = alice.stableId,
            moderatedCommunities = setOf("subshell"),
            directoryLoaded = true,
        )
        val queueReads = mutableListOf<Boolean>()
        var countReads = 0
        val owner = object : LifecycleOwner {
            val registry = LifecycleRegistry.createUnsafe(this)
            override val lifecycle: Lifecycle get() = registry
        }
        owner.registry.currentState = Lifecycle.State.RESUMED
        val restoration = StateRestorationTester(composeRule)
        restoration.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                AccountScopedEffects(
                    state = state,
                    moderatorTools = ModeratorToolsEntryPoints(),
                    redditFeed = FeedEntryPoints(redditSubscriptionsState = RedditSubscriptionsUiState()),
                    activeCustomFeedPath = null,
                    pendingAuthenticatedLandingAccountIdState = mutableStateOf(null),
                    redditModeration = ModerationQueueEntryPoints(
                        redditModerationState = moderation,
                        onLoadRedditModQueue = { _, _, force -> queueReads += force },
                    ),
                    redditModmail = ModmailEntryPoints(
                        onRefreshRedditModmailUnreadCounts = { countReads += 1 },
                    ),
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals("the first composition reads the queue as its tab would", listOf(false), queueReads)

        restoration.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        assertTrue("no forced queue read: $queueReads", queueReads.none { it })
        assertEquals("no Modmail count read", 0, countReads)
    }

    // REVIEW114_A_DAYS_LOG_GOES_WHEN_ITS_DAY_ENDS_V1
    @Test
    fun aDaysLogHasAJobForTheEndOfItsDayAndTurningItOffCancelsIt() {
        ensureWorkManagerInitialized(context)
        val manager = WorkManager.getInstance(context)
        fun job() = manager.getWorkInfosForUniqueWork(DetailedLogExpiry.WORK_NAME).get()

        DetailedLogExpiry.schedule(context, untilEpochMs = 1_000_000L + 86_400_000L, nowEpochMs = 1_000_000L)
        val scheduled = job().single()
        assertEquals(WorkInfo.State.ENQUEUED, scheduled.state)
        assertTrue(scheduled.initialDelayMillis in 86_000_000L..86_400_000L)

        DetailedLogExpiry.cancel(context)
        assertEquals(WorkInfo.State.CANCELLED, job().single().state)
    }
}
