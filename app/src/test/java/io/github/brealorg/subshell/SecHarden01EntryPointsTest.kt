package io.github.brealorg.subshell

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.share.isForeignSharedStream
import io.github.brealorg.subshell.share.isShareIntent
import io.github.brealorg.subshell.shortcuts.LAUNCHER_SHORTCUT_ACCOUNT_EXTRA
import io.github.brealorg.subshell.shortcuts.LAUNCHER_SHORTCUT_ACTION
import io.github.brealorg.subshell.shortcuts.LAUNCHER_SHORTCUT_FEED_PATH_EXTRA
import io.github.brealorg.subshell.shortcuts.LAUNCHER_SHORTCUT_KIND_EXTRA
import io.github.brealorg.subshell.shortcuts.LauncherShortcutLaunchActivity
import io.github.brealorg.subshell.shortcuts.inboxShortcutId
import io.github.brealorg.subshell.shortcuts.launcherShortcutForward
import io.github.brealorg.subshell.shortcuts.takeLauncherShortcutTarget
import io.github.brealorg.subshell.update.UPDATE01_ACTION_OPEN_UPDATE
import io.github.brealorg.subshell.update.UPDATE01_EXTRA_VERSION_CODE
import io.github.brealorg.subshell.update.UPDATE_OPEN_SEAL_EXTRA
import io.github.brealorg.subshell.update.UpdateManifestRelease
import io.github.brealorg.subshell.update.UpdatePackageReplacedReceiver
import io.github.brealorg.subshell.update.UpdatePresentationCoordinator
import io.github.brealorg.subshell.update.UpdateStateStore
import io.github.brealorg.subshell.update.consumeUpdatePresentationIntent
import io.github.brealorg.subshell.update.updateOpenSeal
import io.github.brealorg.subshell.widget.InboxWidgetActions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SECHARDEN01 (security audit run 1, hardening notes h01, h02, h05/h16, h17): what reaches
 * Subshell from outside proves Subshell asked for it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecHarden01EntryPointsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = "reddit:redreader_compatibility:t2_me"

    @After
    fun clearPresentation() {
        UpdatePresentationCoordinator.clear()
    }

    // SECHARDEN01_ONLY_THE_UPDATE_NOTIFICATION_OPENS_THE_UPDATE_V1
    @Test
    fun anotherAppCannotOpenTheStoredUpdateDialog() {
        UpdateStateStore(context).saveAvailableRelease(release())
        fun open() = Intent(UPDATE01_ACTION_OPEN_UPDATE).putExtra(UPDATE01_EXTRA_VERSION_CODE, 242)

        assertTrue(consumeUpdatePresentationIntent(context, open(), currentVersionCode = 241, debug = false))
        assertNull(UpdatePresentationCoordinator.request.value)
        val guessed = open().putExtra(UPDATE_OPEN_SEAL_EXTRA, updateOpenSeal(context, 243))
        assertTrue(consumeUpdatePresentationIntent(context, guessed, currentVersionCode = 241, debug = false))
        assertNull(UpdatePresentationCoordinator.request.value)

        val sealed = open().putExtra(UPDATE_OPEN_SEAL_EXTRA, updateOpenSeal(context, 242))
        assertTrue(consumeUpdatePresentationIntent(context, sealed, currentVersionCode = 241, debug = false))
        assertNotNull(UpdatePresentationCoordinator.request.value)
    }

    // SECHARDEN01_A_USER_PREFIX_DOES_NOT_HIDE_OUR_PROVIDER_V1
    @Test
    fun aUserPrefixedAuthorityIsStillSubshellsOwnProvider() {
        val own = "${context.packageName}.files"
        assertFalse(isForeignSharedStream(context, Uri.parse("content://0@$own/shared_into_subshell/x.jpg")))
        assertFalse(isForeignSharedStream(context, Uri.parse("content://10@$own/diagnostics_reports/a/b.txt")))
        assertTrue(isForeignSharedStream(context, Uri.parse("content://0@com.example.photos/x.jpg")))
    }

    // SECHARDEN01_EACH_LAUNCH_PROOF_HAS_ITS_OWN_TOKEN_V1
    @Test
    fun oneKindOfLaunchProofDoesNotProveAnother() {
        val withShortcutToken = Intent(Intent.ACTION_SEND)
            .setComponent(ComponentName(context, MainActivity::class.java))
            .putExtra(EXTRA_EXTERNAL_LAUNCH_TOKEN, ExternalLaunchToken.shortcut)
        assertFalse(isShareIntent(withShortcutToken))

        val shortcutWithShareToken = shortcutTap().putExtra(EXTRA_EXTERNAL_LAUNCH_TOKEN, ExternalLaunchToken.share)
        assertNull(takeLauncherShortcutTarget(shortcutWithShareToken, requestId = 1L))
        assertFalse(ExternalLaunchToken.share == ExternalLaunchToken.shortcut)
        assertFalse(ExternalLaunchToken.share == ExternalLaunchToken.authCallback)
    }

    // SECHARDEN01_A_SHORTCUT_TAP_NAMES_SUBSHELLS_OWN_TARGET_V1
    @Test
    fun aShortcutTargetSubshellNeverPublishedOnlyOpensTheApp() {
        val chosenByAHost = shortcutTap()
            .putExtra(LAUNCHER_SHORTCUT_KIND_EXTRA, "custom_feed")
            .putExtra(LAUNCHER_SHORTCUT_FEED_PATH_EXTRA, "/user/someone/m/elsewhere")
        val forwarded = launcherShortcutForward(context, chosenByAHost) { setOf(inboxShortcutId(account)) }
        assertFalse(forwarded.hasExtra(EXTRA_EXTERNAL_LAUNCH_TOKEN))
        assertNull(takeLauncherShortcutTarget(forwarded, requestId = 2L))

        val published = launcherShortcutForward(context, shortcutTap()) { setOf(inboxShortcutId(account)) }
        assertEquals(account, takeLauncherShortcutTarget(published, requestId = 3L)?.accountStableId)
    }

    @Test
    fun theInboxWidgetHeaderIsSealedAndAForgedSealIsNot() {
        val header = InboxWidgetActions(context).openInbox(account)
        val forwarded = launcherShortcutForward(context, header) { emptySet() }
        assertEquals(account, takeLauncherShortcutTarget(forwarded, requestId = 4L)?.accountStableId)

        val otherAccount = InboxWidgetActions(context).openInbox(account)
            .putExtra(LAUNCHER_SHORTCUT_ACCOUNT_EXTRA, "reddit:redreader_compatibility:t2_other")
        val moved = launcherShortcutForward(context, otherAccount) { emptySet() }
        assertNull(takeLauncherShortcutTarget(moved, requestId = 5L))
    }

    // SECHARDEN01_WIDGETS_ARE_DRAWN_AGAIN_AFTER_AN_UPDATE_V1
    @Test
    fun anUpdateDrawsTheWidgetsAgain() {
        var refreshed = 0
        UpdatePackageReplacedReceiver().handle(
            context,
            Intent(Intent.ACTION_MY_PACKAGE_REPLACED),
            runtimeEnabled = false,
            widgetRefresh = { refreshed += 1 },
        )
        assertEquals(1, refreshed)
    }

    private fun shortcutTap(): Intent = Intent(LAUNCHER_SHORTCUT_ACTION)
        .setClass(context, LauncherShortcutLaunchActivity::class.java)
        .putExtra(LAUNCHER_SHORTCUT_KIND_EXTRA, "inbox")
        .putExtra(LAUNCHER_SHORTCUT_ACCOUNT_EXTRA, account)

    private fun release() = UpdateManifestRelease(
        schemaVersion = 1,
        channel = "beta",
        versionCode = 242,
        versionName = "0.78.0-beta.1",
        publishedAt = "2026-09-27T10:00:00Z",
        releaseUrl = "https://github.com/brealorg/subshell/releases/tag/v0.78.0-beta.1",
        apkSha256 = "a".repeat(64),
        headline = "A Subshell beta update",
        highlights = listOf("One"),
    )
}
