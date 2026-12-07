package io.github.brealorg.subshell.widget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import io.github.brealorg.subshell.MainActivity
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.inbox.INBOX_NOTIFICATION_ACCOUNT_EXTRA
import io.github.brealorg.subshell.inbox.INBOX_NOTIFICATION_ACTION_OPEN
import io.github.brealorg.subshell.inbox.INBOX_NOTIFICATION_EVENT_EXTRA
import io.github.brealorg.subshell.inbox.INBOX_NOTIFICATION_ITEM_EXTRA
import io.github.brealorg.subshell.inbox.NOTIFICATION_LAUNCH_KEY_EXTRA
import io.github.brealorg.subshell.inbox.NotificationLaunchKey

/**
 * SEC320_THE_WIDGET_NEVER_CARRIES_THE_LAUNCH_KEY_V1 (#320): an Inbox widget row's click is a
 * fill-in intent inside RemoteViews, which the launcher reads in clear. The row names this
 * activity (not exported, no UI, no history) with the account and item only; the notification
 * launch key is added here, inside the process, and the tap goes to the MainActivity in
 * Subshell's own task as a notification tap does.
 */
class InboxWidgetItemLaunchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.let { source -> inboxWidgetItemForward(this, source) }?.let { forward ->
            bestEffort { startActivity(forward) }
        }
        finish()
    }
}

internal const val INBOX_WIDGET_ACTION_OPEN_ITEM = "io.github.brealorg.subshell.action.OPEN_INBOX_WIDGET_ITEM"

internal const val INBOX_WIDGET_ROW_SEAL_EXTRA = "io.github.brealorg.subshell.extra.INBOX_WIDGET_ROW_SEAL"

// SECLEAD01_A_WIDGET_ROW_IS_SEALED_BY_THE_PROCESS_V1 (security audit run 1, lead 1): the widget
// host can start this activity itself with any account and item (Glance's lazy-list template),
// so being reached is no proof that a row asked. A row carries a seal of its account and item;
// the host can repeat a row it was shown (a tap it could make anyway) but not name another.
private const val INBOX_WIDGET_ROW_SEAL_PURPOSE = "inbox-widget-row"

internal fun inboxWidgetRowSeal(context: Context, accountStableId: String, itemId: String): String =
    NotificationLaunchKey.seal(context, INBOX_WIDGET_ROW_SEAL_PURPOSE, accountStableId, itemId)

/** The row's intent: names the item and its seal, carries no key. */
internal fun inboxWidgetItemIntent(context: Context, accountStableId: String, itemId: String): Intent =
    Intent(context, InboxWidgetItemLaunchActivity::class.java)
        .setAction(INBOX_WIDGET_ACTION_OPEN_ITEM)
        .putExtra(INBOX_NOTIFICATION_ACCOUNT_EXTRA, accountStableId)
        .putExtra(INBOX_NOTIFICATION_ITEM_EXTRA, itemId)
        .putExtra(INBOX_WIDGET_ROW_SEAL_EXTRA, inboxWidgetRowSeal(context, accountStableId, itemId))

/**
 * The notification tap a row's intent stands for, or null for anything else. A row without a
 * matching seal (forged, or drawn before the seal existed) opens Subshell as the launcher icon does.
 */
internal fun inboxWidgetItemForward(context: Context, source: Intent): Intent? {
    if (source.action != INBOX_WIDGET_ACTION_OPEN_ITEM) return null
    val account = source.getStringExtra(INBOX_NOTIFICATION_ACCOUNT_EXTRA)?.takeIf(String::isNotBlank) ?: return null
    val item = source.getStringExtra(INBOX_NOTIFICATION_ITEM_EXTRA)?.takeIf(String::isNotBlank) ?: return null
    val sealed = NotificationLaunchKey.sealMatches(
        context,
        source.getStringExtra(INBOX_WIDGET_ROW_SEAL_EXTRA),
        INBOX_WIDGET_ROW_SEAL_PURPOSE,
        account,
        item,
    )
    if (!sealed) {
        return Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return Intent(context, MainActivity::class.java)
        .setAction(INBOX_NOTIFICATION_ACTION_OPEN)
        .putExtra(INBOX_NOTIFICATION_ACCOUNT_EXTRA, account)
        .putExtra(INBOX_NOTIFICATION_ITEM_EXTRA, item)
        // A fresh event per tap, so the same item opens again after the last tap.
        .putExtra(INBOX_NOTIFICATION_EVENT_EXTRA, "widget:$item:${System.nanoTime()}")
        .putExtra(NOTIFICATION_LAUNCH_KEY_EXTRA, NotificationLaunchKey.value(context))
        .addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP or
                (source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY),
        )
}
