package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import io.github.brealorg.subshell.ui.app.rememberChromeScrollConnection
import io.github.brealorg.subshell.ui.components.RouteTopBar
import io.github.brealorg.subshell.ui.components.RouteTopBarScroll
import io.github.brealorg.subshell.ui.components.rememberRouteTopBarScrollBehavior
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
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
import io.github.brealorg.subshell.ui.components.LocalScrollCaptureOverride
import io.github.brealorg.subshell.ui.components.scrollCaptureInProgress
import io.github.brealorg.subshell.ui.components.stickyHeaderOutsideCapture
import io.github.brealorg.subshell.ui.screens.PostScreen
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SCROLLCAPTURE01_A_LONG_SCREENSHOT_HAS_NO_PINNED_HEADER_V1: while Android takes a long
 * screenshot, a sticky header scrolls with the content instead of pinning at the top.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class ScrollCapture01ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var capturing by mutableStateOf(false)

    private fun settle() {
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
    }

    // The lazy list may keep a row that left the screen composed but unplaced: count placed ones.
    private fun shown(text: String) =
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().count { it.layoutInfo.isPlaced }

    @Test
    fun theThreadsCommentHeaderScrollsAwayDuringALongScreenshot() {
        ensureWorkManagerInitialized(context)
        val account = AccountSessionSummary(
            stableId = "reddit:me",
            username = "me_user",
            source = AccountSessionSource.AUTHENTICATED,
            state = AccountSessionState.CONNECTED,
            providerLabel = "Reddit",
        )
        val post = SampleData.posts.first().copy(id = "t3_capture", comments = 30)
        val state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        val thread = RedditCommentsUiState(
            accountStableId = account.stableId,
            postId = post.id,
            comments = (1..30).map { index ->
                Comment(
                    id = "t1_c$index", author = "someone", age = "1h", body = "Comment $index",
                    score = 1, depth = 0, accent = 0xFF336699, parentId = post.id,
                )
            },
            fullDiscussionLoaded = true,
        )
        val coordinator = testVideoPlaybackCoordinator(context)
        composeRule.setContent {
            CompositionLocalProvider(
                LocalVideoPlaybackCoordinator provides coordinator,
                LocalScrollCaptureOverride provides capturing,
            ) {
                PostScreen(post = post, state = state, onBack = {}, redditCommentsState = thread)
            }
        }
        settle()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(25)
        settle()
        assertEquals("the header pins while reading", 1, shown("30 comments"))

        capturing = true
        settle()
        assertEquals("a long screenshot has no pinned header", 0, shown("30 comments"))

        capturing = false
        settle()
        assertEquals("it pins again afterwards", 1, shown("30 comments"))
    }

    @Test
    fun anyStickyHeaderScrollsAwayDuringALongScreenshot() {
        composeRule.setContent {
            CompositionLocalProvider(LocalScrollCaptureOverride provides capturing) {
                val capture = scrollCaptureInProgress
                LazyColumn(modifier = Modifier.testTag("list")) {
                    item("top") { Text("Top") }
                    stickyHeaderOutsideCapture(capture, "header") { Text("Header") }
                    items((1..200).toList()) { index -> Text("Row $index") }
                }
            }
        }
        composeRule.onNodeWithTag("list").performScrollToIndex(120)
        settle()
        assertEquals(1, shown("Header"))
        capturing = true
        settle()
        assertEquals(0, shown("Header"))
        composeRule.onNodeWithTag("list").performScrollToIndex(0)
        settle()
        assertEquals("the header is still a row in its place", 1, shown("Header"))
    }
    /** SCROLLCAPTURE01_THE_BARS_STAND_STILL_DURING_A_LONG_SCREENSHOT_V1, a route's top bar. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun aRoutesTopBarStandsStillDuringALongScreenshot() {
        lateinit var bar: RouteTopBarScroll
        composeRule.setContent {
            CompositionLocalProvider(LocalScrollCaptureOverride provides capturing) {
                bar = rememberRouteTopBarScrollBehavior(ChromeBehavior.HIDE_ON_SCROLL)
                Column {
                    RouteTopBar(title = "Thread", scrollBehavior = bar)
                    LazyColumn(modifier = Modifier.nestedScroll(bar.nestedScrollConnection).testTag("list")) {
                        items((1..200).toList()) { index -> Text("Row $index") }
                    }
                }
            }
        }
        settle()
        // A long screenshot scrolls through the list's semantics, as here.
        capturing = true
        settle()
        composeRule.onNodeWithTag("list").performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, 600f) }
        settle()
        assertEquals("the bar stays where it was", 0f, bar.behavior.state.heightOffset)

        capturing = false
        settle()
        composeRule.onNodeWithTag("list").performSemanticsAction(SemanticsActions.ScrollBy) { val _ = it(0f, 600f) }
        settle()
        assertEquals(
            "outside a long screenshot the same scroll hides it",
            true,
            bar.behavior.state.heightOffset < 0f,
        )
    }

    /** SCROLLCAPTURE01_THE_BARS_STAND_STILL_DURING_A_LONG_SCREENSHOT_V1, the main bars. */
    @Test
    fun theMainBarsStandStillDuringALongScreenshot() {
        val state = SubshellState()
        lateinit var connection: NestedScrollConnection
        var hidePx = 0f
        composeRule.setContent {
            CompositionLocalProvider(LocalScrollCaptureOverride provides capturing) {
                val density = LocalDensity.current
                hidePx = with(density) { 56.dp.toPx() }
                connection = rememberChromeScrollConnection(state, density)
            }
        }
        settle()
        capturing = true
        settle()
        repeat(4) { connection.onPostScroll(Offset(0f, -hidePx), Offset.Zero, NestedScrollSource.UserInput) }
        assertEquals("the bars stay shown", true, state.chromeVisible)

        capturing = false
        settle()
        repeat(4) { connection.onPostScroll(Offset(0f, -hidePx), Offset.Zero, NestedScrollSource.UserInput) }
        assertEquals("outside a long screenshot the same scroll hides them", false, state.chromeVisible)
    }
}
