package io.github.brealorg.subshell.ui

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.RedditModeratorAction
import io.github.brealorg.subshell.data.account.RedditModeratorActionPhase
import io.github.brealorg.subshell.data.account.RedditModeratorActionRequest
import io.github.brealorg.subshell.data.account.RedditModeratorActionUiState
import io.github.brealorg.subshell.data.account.RedditRemovalMessage
import io.github.brealorg.subshell.data.account.RedditRemovalMessageType
import io.github.brealorg.subshell.ui.components.ModeratorQuickActionsHarness
import io.github.brealorg.subshell.ui.components.ModeratorQuickActionsState
import io.github.brealorg.subshell.ui.components.moderatorUndoRequest
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.update.UpdateNotificationCenter
import io.github.brealorg.subshell.update.UpdatePackageReplacedReceiver
import io.github.brealorg.subshell.update.UpdateStateStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** REFINE04_*: refinement group D (owner, 2026-12-13: "vi tar alt"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Refine04GroupDTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    /** REFINE04_AN_UPDATE_INSTALLS_WITHOUT_A_SECOND_QUESTION_V1 */
    @Test
    fun theManifestAsksToUpdateWithoutASecondQuestion() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION"))
        val install = File("src/main/java/io/github/brealorg/subshell/update/UpdateInstall.kt").readText()
        assertTrue(install.contains("setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)"))
    }

    /** REFINE04_A_FINISHED_SELF_UPDATE_SAYS_SO_V1 */
    @Test
    fun aFinishedSelfUpdateIsNotifiedOnceAndOnlyAfterSubshellsOwnCommit() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(NotificationManager::class.java)
        val store = UpdateStateStore(context)
        val replaced = Intent(Intent.ACTION_MY_PACKAGE_REPLACED)
        val now = 1_000_000_000L

        // Another installer (adb, a store) replaced it: no notification.
        UpdatePackageReplacedReceiver().handle(context, replaced, runtimeEnabled = false, versionName = "9.9.9", nowEpochMillis = now)
        assertTrue(shadowOf(manager).allNotifications.isEmpty())

        store.recordSelfInstallCommitted(now)
        UpdatePackageReplacedReceiver().handle(context, replaced, runtimeEnabled = false, versionName = "9.9.9", nowEpochMillis = now + 60_000)
        val posted = shadowOf(manager).allNotifications.single()
        assertEquals("subshell 9.9.9 is installed", shadowOf(posted).contentTitle)
        assertEquals(UpdateNotificationCenter.CHANNEL_ID, posted.channelId)

        manager.cancelAll()
        UpdatePackageReplacedReceiver().handle(context, replaced, runtimeEnabled = false, versionName = "9.9.9", nowEpochMillis = now + 120_000)
        assertTrue("once", shadowOf(manager).allNotifications.isEmpty())

        // A commit long ago (the install failed, a later one came from elsewhere) is not announced.
        store.recordSelfInstallCommitted(now)
        assertFalse(store.takeSelfInstallCommitted(now + UpdateStateStore.SELF_INSTALL_ANNOUNCE_WITHIN_MILLIS + 1))
    }

    private fun request(action: RedditModeratorAction, message: RedditRemovalMessage? = null) = RedditModeratorActionRequest(
        accountStableId = "reddit:mod",
        communityName = "test",
        thingFullname = "t3_one",
        action = action,
        removalMessage = message,
    )

    /** REFINE04_A_REMOVAL_CAN_BE_UNDONE_V1 */
    @Test
    fun onlyARemovalWithoutAMessageCanBeUndoneAndUndoApproves() {
        assertEquals(RedditModeratorAction.APPROVE, moderatorUndoRequest(request(RedditModeratorAction.REMOVE))?.action)
        assertEquals(RedditModeratorAction.APPROVE, moderatorUndoRequest(request(RedditModeratorAction.SPAM))?.action)
        assertNull("Reddit has no unapprove", moderatorUndoRequest(request(RedditModeratorAction.APPROVE)))
        assertNull(moderatorUndoRequest(request(RedditModeratorAction.LOCK)))
        assertNull(
            "a sent removal message cannot be taken back",
            moderatorUndoRequest(request(RedditModeratorAction.REMOVE, RedditRemovalMessage(RedditRemovalMessageType.PUBLIC, "Rule 1"))),
        )
    }

    private fun showRemovalNotice(account: androidx.compose.runtime.MutableState<String>, sent: MutableList<RedditModeratorActionRequest>): ViewportErrorHostState {
        val removed = request(RedditModeratorAction.REMOVE)
        val notices = ViewportErrorHostState()
        val quickActions = ModeratorQuickActionsState().apply { awaiting = removed }
        composeRule.setContent {
            ModeratorQuickActionsHarness(
                accountStableId = account.value,
                actionState = RedditModeratorActionUiState(
                    phase = RedditModeratorActionPhase.SUCCEEDED,
                    request = removed,
                    completionRevision = 1,
                ),
                onModerate = { sent += it },
                notices = notices,
                quickActions = quickActions,
            ) {}
        }
        composeRule.waitForIdle()
        return notices
    }

    @Test
    fun undoInTheRemovalNoticeApprovesTheItem() {
        val sent = mutableListOf<RedditModeratorActionRequest>()
        val notices = showRemovalNotice(androidx.compose.runtime.mutableStateOf("reddit:mod"), sent)
        assertEquals("Post removed", notices.currentRequest?.presentation?.title?.s)
        assertEquals("Undo", notices.currentRequest?.presentation?.primaryAction?.label?.s)

        notices.retryCurrent()
        composeRule.waitForIdle()
        assertEquals(listOf(RedditModeratorAction.APPROVE), sent.map { it.action })
        assertEquals("t3_one", sent.single().thingFullname)
    }

    @Test
    fun undoAfterAnAccountSwitchSendsNothing() {
        val sent = mutableListOf<RedditModeratorActionRequest>()
        val account = androidx.compose.runtime.mutableStateOf("reddit:mod")
        val notices = showRemovalNotice(account, sent)
        composeRule.runOnIdle { account.value = "reddit:other" }
        composeRule.waitForIdle()
        notices.retryCurrent()
        composeRule.waitForIdle()
        assertTrue(sent.isEmpty())
    }

    /** REFINE04_A_FILTERED_USER_IS_FOLDED_IN_COMMENTS_V1 */
    @Test
    fun theUsersListFoldsCommentsOnlyWithTheSwitchOn() {
        val filters = ContentFilters()
            .adding(ContentFilterType.USER, "Someone")
            .addingScoped(ContentFilterType.USER, "local", "r/test")
        assertFalse("off by default", filters.hidesCommentAuthor("someone", "test"))
        val on = filters.copy(usersInComments = true)
        assertTrue(on.hidesCommentAuthor("Someone", "anywhere"))
        assertTrue(on.hidesCommentAuthor("local", "test"))
        assertFalse("scoped to its community", on.hidesCommentAuthor("local", "other"))
        assertFalse(on.hidesCommentAuthor("[deleted]", "test"))
        assertFalse(on.hidesCommentAuthor("other", "test"))
        // Stored and read back with the other filters (and so backed up with them).
        val stored = on.toStorageMap()
        assertEquals("1", stored[CONTENT_FILTER_USERS_IN_COMMENTS_KEY])
        assertTrue(ContentFilters.fromStorageMap(stored).usersInComments)
        assertFalse(ContentFilters.fromStorageMap(filters.toStorageMap()).usersInComments)
        assertTrue(CONTENT_FILTER_USERS_IN_COMMENTS_KEY in CONTENT_FILTER_STORAGE_KEYS)
    }

    @Test
    fun theUsersPageHasTheCommentSwitch() {
        var turnedOn: Boolean? = null
        composeRule.setContent {
            io.github.brealorg.subshell.ui.theme.SubshellTheme {
                io.github.brealorg.subshell.ui.screens.ContentFiltersScreen(
                    filters = ContentFilters().adding(ContentFilterType.USER, "pest"),
                    onAdd = { _, _, _ -> },
                    onRemove = { _, _, _ -> },
                    onBack = {},
                    onUsersInCommentsChange = { turnedOn = it },
                )
            }
        }
        composeRule.onNodeWithText("Users").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Also in comment sections").performClick()
        composeRule.waitForIdle()
        assertEquals(true, turnedOn)
    }
}
