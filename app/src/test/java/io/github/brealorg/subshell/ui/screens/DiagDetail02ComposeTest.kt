package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.diagnostics.DetailedDiagnosticLog
import io.github.brealorg.subshell.data.diagnostics.DetailedDiagnostics
import io.github.brealorg.subshell.data.diagnostics.DetailedLogMode
import io.github.brealorg.subshell.data.diagnostics.DetailedLogSummary
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * DIAGDETAIL02_EVERY_WAY_IN_PASSES_A_WARNING_V1 (owner 2026-12-17): turning the detailed log on
 * asks first in the warning dialog; always-on and sharing need the box ticked before the red
 * action can be pressed; the share warning names what the log holds and can show the text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class DiagDetail02ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val directory: File = Files.createTempDirectory("diag-detail-02-compose").toFile()
    private val log = DetailedDiagnosticLog(directory, CachePayloadSeal.Plain)

    @After
    fun tearDown() {
        DetailedDiagnostics.installForTest(null)
        directory.deleteRecursively()
    }

    private fun scrollTo(text: String) {
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text))
    }

    private fun click(text: String) {
        composeRule.onNode(hasClickAction() and hasText(text)).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
    }

    @Test
    fun turningItOnForADayAsksFirstAndCancelLeavesItOff() {
        ensureWorkManagerInitialized(context)
        DetailedDiagnostics.installForTest(log)
        composeRule.setContent { DiagnosticsScreen(onBack = {}) }
        composeRule.waitForIdle()
        scrollTo("Turn on for 24 hours")
        click("Turn on for 24 hours")
        composeRule.onNodeWithText("Turn on detailed logging?").assertExists()
        click("Cancel")
        assertEquals(DetailedLogMode.OFF, log.state().mode)

        click("Turn on for 24 hours")
        click("Turn on")
        composeRule.waitUntil(5_000) { log.state().mode == DetailedLogMode.DAY }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Entries kept: 0").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(DetailedDiagnostics.isOn)
        // Nothing to share yet.
        composeRule.onNode(hasClickAction() and hasText("Share detailed log")).assertIsNotEnabled()
    }

    @Test
    fun alwaysOnNeedsTheBoxBeforeItsRedAction() {
        var confirmed = false
        composeRule.setContent { DetailedLoggingEnableDialog(always = true, onConfirm = { confirmed = true }, onDismiss = {}) }
        composeRule.onNodeWithText("Keep detailed logging always on?").assertExists()
        composeRule.onNodeWithText("Not recommended.", substring = true).assertExists()
        composeRule.onNode(hasClickAction() and hasText("Keep on anyway")).assertIsNotEnabled()
        composeRule.onNodeWithText("I understand that this keeps a record of what I read").performClick()
        composeRule.onNode(hasClickAction() and hasText("Keep on anyway")).assertIsEnabled().performClick()
        assertTrue(confirmed)
    }

    @Test
    fun sharingNamesWhatTheLogHoldsShowsItAndNeedsTheBox() {
        var shared = false
        composeRule.setContent {
            DetailedLogShareDialog(
                summary = DetailedLogSummary(entries = 14, addresses = 6, communities = 3, postIds = 9, traces = 2),
                text = "subshell detailed diagnostic log\nurl: https://v.redd.it/abc/DASH_720.mp4?…",
                onShare = { shared = true },
                onDismiss = {},
            )
        }
        composeRule.onNodeWithText("Share detailed log?").assertExists()
        listOf("Web addresses", "Community names", "Post IDs", "Full error traces", "14", "6", "9").forEach { label ->
            assertTrue(label, composeRule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty())
        }
        assertEquals(0, composeRule.onAllNodesWithTag("detailed-log-text").fetchSemanticsNodes().size)
        click("Show what is sent")
        assertEquals(1, composeRule.onAllNodesWithTag("detailed-log-text").fetchSemanticsNodes().size)
        composeRule.onNode(hasClickAction() and hasText("Share anyway")).assertIsNotEnabled()
        assertFalse(shared)
        composeRule.onNodeWithText("I understand that this shows what I have read").performClick()
        composeRule.onNode(hasClickAction() and hasText("Share anyway")).assertIsEnabled().performClick()
        assertTrue(shared)
    }
}
