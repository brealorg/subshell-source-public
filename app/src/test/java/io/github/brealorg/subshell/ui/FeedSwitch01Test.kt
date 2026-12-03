package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FEEDSWITCH01 + ROOTBACK02 (owner 2026-11-30): an edge swipe in All took the reader to Home,
 * and back in All the place was gone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class FeedSwitch01Test {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val account = AccountSessionSummary(
        stableId = "reddit:test",
        username = "connected-user",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )

    private fun setUp(): Pair<SubshellState, OnBackPressedDispatcher> {
        val state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        val context = ApplicationProvider.getApplicationContext<Application>()
        ensureWorkManagerInitialized(context)
        lateinit var dispatcher: OnBackPressedDispatcher
        composeRule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            SubshellApp(videoPlaybackCoordinator = testVideoPlaybackCoordinator(context), state = state)
        }
        composeRule.waitForIdle()
        return state to dispatcher
    }

    // FEEDSWITCH01_ANOTHER_FEED_KEEPS_ITS_PLACE_V1
    @Test
    fun changingFeedsKeepsThePlaceAndPickingTheSameFeedGoesToTheTop() {
        val state = SubshellState(initialInteractionSideConfigured = true)
        val before = state.homeScrollToTopRequest

        state.selectFeedSource(FeedSource.ALL)
        state.selectFeedSource(FeedSource.HOME)
        state.selectFeedSource(FeedSource.ALL)
        assertEquals("a feed change asks for no scroll to the top", before, state.homeScrollToTopRequest)

        state.selectFeedSource(FeedSource.ALL)
        assertEquals("picking the feed shown again does", before + 1, state.homeScrollToTopRequest)
        // The Home tab, tapped on Home, still goes to the top.
        state.tapMainTab(MainDestination.HOME)
        assertEquals(before + 2, state.homeScrollToTopRequest)
    }

    // ROOTBACK02_LEAVING_A_FEED_FOLLOWS_THE_GESTURE_V1
    @Test
    fun anEdgeSwipeThatIsTakenBackLeavesTheFeedAlone() {
        val (state, dispatcher) = setUp()
        composeRule.runOnIdle { state.selectFeedSource(FeedSource.ALL) }
        composeRule.waitForIdle()

        fun menuButtonLeft() = composeRule.onAllNodes(hasContentDescription("Open navigation"))
            .fetchSemanticsNodes().first().boundsInRoot.left
        val restingLeft = menuButtonLeft()
        composeRule.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(120f, 900f, 0.4f, BackEventCompat.EDGE_LEFT))
        }
        composeRule.waitForIdle()
        val during = menuButtonLeft()
        assertTrue("the feed shrinks with the gesture: $restingLeft -> $during", kotlin.math.abs(during - restingLeft) > 1f)
        composeRule.runOnUiThread { dispatcher.dispatchOnBackCancelled() }
        composeRule.waitForIdle()
        assertEquals("a cancelled gesture stays in All", FeedSource.ALL, state.feedSource)

        composeRule.runOnUiThread {
            dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 900f, 0f, BackEventCompat.EDGE_LEFT))
            dispatcher.dispatchOnBackProgressed(BackEventCompat(300f, 900f, 0.9f, BackEventCompat.EDGE_LEFT))
            dispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        assertEquals("a finished one goes to Home", FeedSource.HOME, state.feedSource)
    }
}
