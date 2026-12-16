package io.github.brealorg.subshell.ui

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.inbox.InboxNotificationChannel
import io.github.brealorg.subshell.ui.screens.NotificationTypesSettingsScreen
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** INBOXCHANNELS01 (#327): what Notification types says about Android's channels. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h2000dp")
class InboxChannels01ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = AccountSessionSummary("reddit:b", "reader", AccountSessionSource.AUTHENTICATED, AccountSessionState.CONNECTED, "Reddit")

    private fun count(text: String) = composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    /** INBOXCHANNELS01_A_TYPE_ANDROID_BLOCKS_SAYS_SO_V1 + ANDROID_SETS_HOW_EACH_TYPE_SOUNDS */
    @Test
    fun aTypeOffInAndroidSaysSoAndThePageOpensAndroidsSettings() {
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(InboxNotificationChannel.MODMAIL.id, "Modmail", NotificationManager.IMPORTANCE_NONE),
        )
        manager.createNotificationChannel(
            NotificationChannel(InboxNotificationChannel.REPLIES.id, "Replies", NotificationManager.IMPORTANCE_DEFAULT),
        )
        val state = SubshellState(initialAccountSessions = listOf(account), initialActiveAccountId = account.stableId)

        composeRule.setContent { SubshellTheme { NotificationTypesSettingsScreen(state = state, onBack = {}) } }
        composeRule.waitForIdle()

        assertEquals("only Modmail is off", 1, count("Off in Android's settings"))
        val modmailRow = composeRule.onAllNodesWithText("Moderator conversations", useUnmergedTree = true)
            .fetchSemanticsNodes().single().boundsInRoot
        val offLine = composeRule.onAllNodesWithText("Off in Android's settings", useUnmergedTree = true)
            .fetchSemanticsNodes().single().boundsInRoot
        assertEquals("the line sits under Modmail's description", true, offLine.top >= modmailRow.bottom - 1f)
        assertEquals(1, count("Sound, vibration and pop-ups for each type are set in Android's settings."))
        assertEquals(1, count("Open Android's settings"))
    }
}
