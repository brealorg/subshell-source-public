package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.applock.AppLockEntryPoints
import io.github.brealorg.subshell.applock.AppLockSettings
import io.github.brealorg.subshell.applock.LocalAppLock
import io.github.brealorg.subshell.backup.SettingsBackupRepository
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.ui.AccountFilter
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FEEDFILTER01_ACCOUNTS_IN_ALL_AND_POPULAR_ARE_FILTERED_V1: the rows on Content filters. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class FeedFilter01SettingsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val state = SubshellState(initialInteractionSideConfigured = true)

    private fun render() {
        ensureWorkManagerInitialized(context)
        val repository = SettingsBackupRepository(context, "test")
        composeRule.setContent {
            CompositionLocalProvider(
                LocalAppLock provides AppLockEntryPoints(
                    settings = AppLockSettings(),
                    deviceUnlockAvailable = true,
                    onChange = {},
                    onRequestUnlock = {},
                    onRequestUnlockFor = { _, _, _ -> },
                ),
            ) {
                SubshellTheme {
                    SettingsScreen(
                        state = state,
                        backupRepository = repository,
                        onBack = {},
                        initialDestinationName = SettingsDestination.CONTENT_FILTERS.name,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun scrollTo(text: String) {
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(text))
        composeRule.waitForIdle()
    }

    private fun enabled(text: String): Boolean = composeRule.onAllNodes(hasText(text)).onFirst().fetchSemanticsNode()
        .let { node -> generateSequence(node) { it.parent }.none { SemanticsProperties.Disabled in it.config } }

    @Test
    fun theFilterIsOffAndItsLimitsAreGreyedUntilItIsOn() {
        render()
        scrollTo("Minimum comment karma")
        assertFalse(state.contentFilters.accounts.enabled)
        assertFalse(enabled("Minimum comment karma"))

        scrollTo("Filter accounts in All and Popular")
        composeRule.onAllNodes(hasText("Filter accounts in All and Popular")).onFirst().performClick()
        composeRule.waitForIdle()
        assertTrue(state.contentFilters.accounts.enabled)
        scrollTo("Minimum comment karma")
        assertTrue(enabled("Minimum comment karma"))
        // FEEDFILTER02_A_HIDDEN_PROFILE_COUNTS_ONLY_WITH_LITTLE_KARMA_V1: the row says what it checks.
        scrollTo("Hide hidden profiles with little karma")
        assertTrue(enabled("Hide hidden profiles with little karma"))
    }

    @Test
    fun aLimitIsPickedFromTheListAndKept() {
        state.updateAccountFilter(AccountFilter(enabled = true))
        render()
        scrollTo("Maximum post karma")
        composeRule.onAllNodes(hasText("Maximum post karma")).onFirst().performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasText("1,000,000")).onFirst().performClick()
        composeRule.waitForIdle()
        assertEquals(1_000_000L, state.contentFilters.accounts.maxPostKarma)
        scrollTo("Maximum post karma")
        assertTrue(composeRule.onAllNodes(hasText("1,000,000")).fetchSemanticsNodes().isNotEmpty())
    }
}
