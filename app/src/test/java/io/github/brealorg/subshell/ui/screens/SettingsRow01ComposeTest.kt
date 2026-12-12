package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.applock.AppLockEntryPoints
import io.github.brealorg.subshell.applock.AppLockSettings
import io.github.brealorg.subshell.applock.LocalAppLock
import io.github.brealorg.subshell.backup.SettingsBackupRepository
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * SETTINGSROW01 (2026-12-08): on the Settings area list the icon sits in the middle of its
 * row whether the description takes one line or two. material3 1.5 put it (and the text) at
 * the top of a row whose description wrapped, which made the list look unevenly spaced.
 * A narrow window makes some descriptions wrap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w260dp-h1400dp")
class SettingsRow01ComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val state = SubshellState(initialInteractionSideConfigured = true)

    private val areaTitles = listOf(
        "Accounts", "Appearance", "Navigation & gestures", "Feeds & content",
        "Media & links", "Comments", "Notifications", "Privacy & security",
    )

    @Test
    fun everyAreaIconIsInTheMiddleOfItsRow() {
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
                    SettingsScreen(state = state, backupRepository = repository, onBack = {})
                }
            }
        }
        composeRule.waitForIdle()
        val density = context.resources.displayMetrics.density
        val rows = mutableMapOf<String, SemanticsNode>()
        fun walk(node: SemanticsNode) {
            val title = node.children.firstNotNullOfOrNull { child ->
                child.config.getOrNull(SemanticsProperties.Text)?.joinToString()?.takeIf { it in areaTitles }
            }
            if (title != null) rows[title] = node
            node.children.forEach(::walk)
        }
        walk(composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode())
        assertEquals(areaTitles.toSet(), rows.keys)

        var wrapped = 0
        rows.forEach { (title, row) ->
            val rowHeight = row.boundsInRoot.height / density
            if (rowHeight > 80f) wrapped++
            val icon = row.children.first { abs(it.boundsInRoot.height / density - 42.5f) < 1f }
            val offset = (icon.boundsInRoot.center.y - row.boundsInRoot.center.y) / density
            assertTrue("$title: icon is ${offset}dp from the middle of a ${rowHeight}dp row", abs(offset) < 0.6f)
        }
        assertTrue("no description wrapped, so the test proves nothing", wrapped > 0)
    }
}
