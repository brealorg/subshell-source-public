package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.backup.SettingsBackupRepository
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.ui.SubshellSettings
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SAVEDLIBRARY02_THE_RESTORE_PREVIEW_SCROLLS_V1: every part of the preview can be read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h700dp")
class SavedLibrary02RestoreDialogComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun theLastLineOfTheRestorePreviewCanBeReached() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        ensureWorkManagerInitialized(application)
        val repository = SettingsBackupRepository(application, appVersion = "test")
        val _ = repository.saveCurrent(name = "Setup", settings = SubshellSettings())
        composeRule.setContent {
            SubshellTheme { BackupRestoreScreen(state = SubshellState(), repository = repository, onBack = {}) }
        }
        composeRule.waitUntil(10_000) {
            runCatching {
                composeRule.onAllNodes(hasScrollToNodeAction()).onFirst()
                    .performScrollToNode(hasText("Restore") and hasClickAction())
            }.isSuccess
        }
        composeRule.onAllNodes(hasText("Restore") and hasClickAction()).onLast()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodes(hasText("Restore Setup?")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("subshell backs up your current setup first", substring = true, ignoreCase = true)
            .performScrollTo().assertIsDisplayed()
    }
}
