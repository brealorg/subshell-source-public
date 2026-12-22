package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.backup.SettingsBackupRepository
import io.github.brealorg.subshell.data.FakeSubshellRepository
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.reading.ReadingKeep
import io.github.brealorg.subshell.data.reading.ReadingStats
import io.github.brealorg.subshell.data.reading.ReadingStatsStore
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import java.nio.file.Files
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SETTINGSPAGESTATE01 (owner 2026-12-21): a change between one and two panes (rotation, fold)
 * keeps what the reader chose on a Settings page, not only which page is open.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w1280dp-h800dp")
class SettingsPageState01Test {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = AccountSessionSummary(
        stableId = "reddit:test",
        username = "connected-user",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )
    private var day = LocalDate.of(2026, 12, 14).toEpochDay()
    private val store = ReadingStatsStore(Files.createTempDirectory("settings-page-state").toFile(), today = { day })

    @After
    fun tearDown() {
        ReadingStats.installForTest(null)
    }

    private fun yearChosen(): Int = composeRule.onAllNodes(
        hasText("12 months") and SemanticsMatcher.expectValue(SemanticsProperties.Selected, true),
    ).fetchSemanticsNodes().size

    private fun count(text: String): Int = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun app(mode: TabletLayoutMode): SubshellState {
        ensureWorkManagerInitialized(context)
        SettingsBackupRepository(context, appVersion = "test").dismissFolderOnboarding()
        val state = SubshellState(
            repository = FakeSubshellRepository(),
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        state.updateTabletLayoutMode(mode)
        store.setEnabled(true)
        store.setKeep(ReadingKeep.UNTIL_DELETED)
        store.record(state.activeAccountId, "pics", opens = 1, seconds = 600)
        ReadingStats.installForTest(store)
        composeRule.setContent {
            SubshellApp(videoPlaybackCoordinator = testVideoPlaybackCoordinator(context), state = state)
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { state.openSecondary(SecondaryDestination.SETTINGS) }
        composeRule.waitForIdle()
        return state
    }

    // SETTINGSPAGESTATE01_A_LAYOUT_CHANGE_KEEPS_THE_PAGES_CHOICES_V1
    @Test
    fun aLayoutChangeKeepsTheChosenUsagePeriod() {
        val state = app(TabletLayoutMode.SPLIT)
        val usageRow = hasText("Usage") and hasClickAction()
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(usageRow)
        composeRule.onAllNodes(usageRow).onFirst().performClick()
        composeRule.waitUntil(5_000) { count("Count my usage") == 1 }
        composeRule.onNodeWithText("12 months").performClick()
        composeRule.waitUntil(5_000) { yearChosen() == 1 }

        // One pane, as a rotation or a fold to the cover screen gives.
        composeRule.runOnIdle { state.updateTabletLayoutMode(TabletLayoutMode.SINGLE) }
        composeRule.waitForIdle()
        assertEquals("still Usage", 1, count("Count my usage"))
        assertEquals("still the year, not 7 days", 1, yearChosen())

        // Two panes again.
        composeRule.runOnIdle { state.updateTabletLayoutMode(TabletLayoutMode.SPLIT) }
        composeRule.waitForIdle()
        assertEquals(1, count("Count my usage"))
        assertEquals(1, yearChosen())
    }
}
