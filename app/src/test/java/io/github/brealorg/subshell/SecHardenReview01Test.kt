package io.github.brealorg.subshell

import android.app.Application
import android.content.Intent
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.backup.sync.MemoryFolder
import io.github.brealorg.subshell.backup.sync.SYNC_ROUND_MAX_FILES
import io.github.brealorg.subshell.backup.sync.SyncFile
import io.github.brealorg.subshell.backup.sync.SyncModule
import io.github.brealorg.subshell.backup.sync.encodeSyncFile
import io.github.brealorg.subshell.backup.sync.planDeviceSync
import io.github.brealorg.subshell.backup.sync.syncFileName
import io.github.brealorg.subshell.chat.redditChatWebTokenServes
import io.github.brealorg.subshell.shortcuts.LAUNCHER_SHORTCUT_ACCOUNT_EXTRA
import io.github.brealorg.subshell.shortcuts.LAUNCHER_SHORTCUT_ACTION
import io.github.brealorg.subshell.shortcuts.LAUNCHER_SHORTCUT_KIND_EXTRA
import io.github.brealorg.subshell.shortcuts.LauncherShortcutLaunchActivity
import io.github.brealorg.subshell.shortcuts.launcherShortcutForward
import io.github.brealorg.subshell.shortcuts.takeLauncherShortcutTarget
import io.github.brealorg.subshell.ui.PortableBackupState
import io.github.brealorg.subshell.ui.SubshellSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** dev2's review of SECHARDEN01-09 (2026-12-04): what the hardening broke or left open. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecHardenReview01Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = "reddit:redreader_compatibility:t2_b"

    // SECHARDEN01REVIEW01_A_CONVERSATION_SHORTCUT_OPENS_ITS_INBOX_V1
    @Test
    fun aConversationShortcutOfAnInactiveAccountOpensItsInbox() {
        val tap = Intent(LAUNCHER_SHORTCUT_ACTION)
            .setClass(context, LauncherShortcutLaunchActivity::class.java)
            .putExtra(LAUNCHER_SHORTCUT_KIND_EXTRA, "inbox")
            .putExtra(LAUNCHER_SHORTCUT_ACCOUNT_EXTRA, account)

        val opened = launcherShortcutForward(context, Intent(tap)) { setOf("conversation:$account:alice") }
        assertEquals(account, takeLauncherShortcutTarget(opened, requestId = 1L)?.accountStableId)

        val another = launcherShortcutForward(context, Intent(tap)) { setOf("conversation:reddit:other:alice") }
        assertNull(takeLauncherShortcutTarget(another, requestId = 2L))
    }

    // SECHARDEN02REVIEW01_THE_WEB_SIGN_IN_OF_ANOTHER_ACCOUNT_IS_NO_TOKEN_V1
    @Test
    fun aMintedTokenForAnotherAccountIsNotHandedOut() {
        fun jwt(sub: String) = "h." + Base64.encodeToString(
            """{"sub":"$sub"}""".toByteArray(),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        ) + ".s"
        assertTrue(redditChatWebTokenServes(jwt("t2_me"), "me"))
        assertFalse(redditChatWebTokenServes(jwt("t2_other"), "me"))
        assertTrue(redditChatWebTokenServes(jwt("t2_other"), null))
        assertTrue("an unreadable token is left to whoami", redditChatWebTokenServes("opaque", "me"))
    }

    // SECHARDEN07REVIEW01_ONLY_THE_OWN_FILE_IS_READ_OUTSIDE_THE_BUDGET_V1
    @Test
    fun aFirstSyncReadsTheBudgetOfPeersAndCallsNoSkippedFileUnreadable() {
        val folder = MemoryFolder()
        repeat(SYNC_ROUND_MAX_FILES + 4) { index ->
            folder.files[syncFileName("peer$index")] = encodeSyncFile(SyncFile("peer$index", "Peer", 1_000, emptyList()))
        }
        val lists = PortableBackupState(
            settings = SubshellSettings(),
            joinedCommunityIdsByAccount = emptyMap(),
            favoriteCommunityNamesByAccount = emptyMap(),
            favoriteCustomFeedPathsByAccount = emptyMap(),
            hiddenCommunityNamesByAccount = emptyMap(),
            communityMutesByAccount = emptyMap(),
            postComposerDraftsByAccount = emptyMap(),
            moderatorSavedResponses = emptyList(),
            userTagsByAccount = emptyMap(),
        )

        val plan = planDeviceSync(folder, "me-device", lists, SyncModule.entries.toSet(), now = 2_000)

        assertEquals(SYNC_ROUND_MAX_FILES, plan.peers.size)
        assertEquals(0, plan.unreadableFiles)
    }
}
