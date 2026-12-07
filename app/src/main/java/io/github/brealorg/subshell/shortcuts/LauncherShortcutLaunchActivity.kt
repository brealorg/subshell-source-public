package io.github.brealorg.subshell.shortcuts

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.content.pm.ShortcutManagerCompat
import io.github.brealorg.subshell.EXTRA_EXTERNAL_LAUNCH_TOKEN
import io.github.brealorg.subshell.ExternalLaunchToken
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.externalLaunchForward
import io.github.brealorg.subshell.inbox.NotificationLaunchKey

/**
 * LINKAUDIT01_A_SHORTCUT_REACHES_THE_RUNNING_SUBSHELL_V1 (code review 2026-11-24): launcher
 * shortcuts named MainActivity directly, so they skipped the forward into Subshell's own task
 * (OCB-577); the launcher's NEW_TASK (and on some launchers CLEAR_TASK) could start a second
 * MainActivity or clear the running one. They land here (no UI, no history) and are forwarded
 * like links and shares. Not ExternalLaunchActivity: that one is switched off while the browser
 * has a Reddit page (#308), which would stop the shortcuts too.
 */
class LauncherShortcutLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.let { source ->
            bestEffort { startActivity(launcherShortcutForward(this, source)) }
        }
        finish()
    }
}

/**
 * SEC320_A_SHORTCUT_TAP_CARRIES_THE_PROCESS_TOKEN_V1 (#320): the forward of a shortcut tap. Only
 * this non-exported activity adds the per-process token MainActivity asks a shortcut for.
 */
internal fun launcherShortcutForward(
    context: Context,
    source: Intent,
    publishedShortcutIds: () -> Set<String> = { publishedLauncherShortcutIds(context) },
): Intent {
    val asked = source.action == LAUNCHER_SHORTCUT_ACTION &&
        isSubshellsShortcutTarget(context, source, publishedShortcutIds)
    return externalLaunchForward(context, source).apply {
        removeExtra(LAUNCHER_SHORTCUT_SEAL_EXTRA)
        if (asked) putExtra(EXTRA_EXTERNAL_LAUNCH_TOKEN, ExternalLaunchToken.shortcut)
    }
}

internal const val LAUNCHER_SHORTCUT_SEAL_EXTRA = "subshell.shortcut.seal"
private const val LAUNCHER_SHORTCUT_SEAL_PURPOSE = "launcher-shortcut-target"

/**
 * SECHARDEN01_A_SHORTCUT_TAP_NAMES_SUBSHELLS_OWN_TARGET_V1 (security audit run 1, h17): this
 * activity is not exported, but Glance's lazy-list click template lets a widget host reach it
 * with extras it chose (any account, any custom-feed path). A tap counts only when its target is
 * one of Subshell's own shortcuts (dynamic or pinned) or carries a seal Subshell made for it (the
 * Inbox widget's header); anything else only opens the app.
 */
internal fun isSubshellsShortcutTarget(
    context: Context,
    intent: Intent,
    publishedShortcutIds: () -> Set<String>,
): Boolean {
    val target = launcherShortcutTargetOrNull(
        action = intent.action,
        kind = intent.getStringExtra(LAUNCHER_SHORTCUT_KIND_EXTRA),
        accountStableId = intent.getStringExtra(LAUNCHER_SHORTCUT_ACCOUNT_EXTRA),
        feedPath = intent.getStringExtra(LAUNCHER_SHORTCUT_FEED_PATH_EXTRA),
        requestId = 0L,
    ) ?: return false
    val id = launcherShortcutTargetId(target)
    if (NotificationLaunchKey.sealMatches(
            context,
            intent.getStringExtra(LAUNCHER_SHORTCUT_SEAL_EXTRA),
            LAUNCHER_SHORTCUT_SEAL_PURPOSE,
            id,
        )
    ) {
        return true
    }
    val published = runCatching(publishedShortcutIds).getOrDefault(emptySet())
    if (id in published) return true
    // SECHARDEN01REVIEW01_A_CONVERSATION_SHORTCUT_OPENS_ITS_INBOX_V1 (review): a conversation
    // shortcut (`conversation:<account>:<sender>`, long-lived, pinned or cached) opens that
    // account's Inbox; `inbox:<account>` exists only for the active account with launcher
    // shortcuts on.
    return target is LauncherShortcutTarget.Inbox &&
        published.any { publishedId -> publishedId.startsWith("conversation:${target.accountStableId}:") }
}

/** The seal [isSubshellsShortcutTarget] takes for a target Subshell hands out itself. */
internal fun launcherShortcutTargetSeal(context: Context, target: LauncherShortcutTarget): String =
    NotificationLaunchKey.seal(context, LAUNCHER_SHORTCUT_SEAL_PURPOSE, launcherShortcutTargetId(target))

private fun launcherShortcutTargetId(target: LauncherShortcutTarget): String = when (target) {
    is LauncherShortcutTarget.CustomFeed -> customFeedShortcutId(target.accountStableId, target.path)
    is LauncherShortcutTarget.Inbox -> inboxShortcutId(target.accountStableId)
}

private fun publishedLauncherShortcutIds(context: Context): Set<String> =
    ShortcutManagerCompat.getShortcuts(
        context,
        ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or
            ShortcutManagerCompat.FLAG_MATCH_PINNED or
            ShortcutManagerCompat.FLAG_MATCH_CACHED,
    ).filter { shortcut -> shortcut.isEnabled }
        .mapTo(mutableSetOf()) { shortcut -> shortcut.id }
