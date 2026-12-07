package io.github.brealorg.subshell.widget

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.MainActivity
import io.github.brealorg.subshell.inbox.INBOX_NOTIFICATION_ACCOUNT_EXTRA
import io.github.brealorg.subshell.inbox.INBOX_NOTIFICATION_ITEM_EXTRA
import io.github.brealorg.subshell.inbox.takeInboxNotificationTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SECLEAD01_A_WIDGET_ROW_IS_SEALED_BY_THE_PROCESS_V1 (security audit run 1, lead 1): the widget
 * host holds Glance's mutable lazy-list template and can start InboxWidgetItemLaunchActivity
 * itself, with any account and item. Only a row Subshell drew becomes a notification tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecLead01WidgetRowSealTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun forged(account: String, item: String) = Intent(context, InboxWidgetItemLaunchActivity::class.java)
        .setAction(INBOX_WIDGET_ACTION_OPEN_ITEM)
        .putExtra(INBOX_NOTIFICATION_ACCOUNT_EXTRA, account)
        .putExtra(INBOX_NOTIFICATION_ITEM_EXTRA, item)

    private fun assertOnlyOpensTheApp(forward: Intent?) {
        assertEquals(MainActivity::class.java.name, forward?.component?.className)
        assertEquals(Intent.ACTION_MAIN, forward?.action)
        assertNull(takeInboxNotificationTarget(context, forward!!))
    }

    @Test
    fun aRowTheHostMadeUpOnlyOpensTheApp() {
        assertOnlyOpensTheApp(inboxWidgetItemForward(context, forged("reddit:other", "t4_b")))
    }

    @Test
    fun aRowsSealDoesNotCarryOverToAnotherItemOrAccount() {
        val shown = InboxWidgetActions(context).openItem("reddit:me", "t1_a")

        assertOnlyOpensTheApp(inboxWidgetItemForward(context, Intent(shown).putExtra(INBOX_NOTIFICATION_ITEM_EXTRA, "t4_b")))
        assertOnlyOpensTheApp(
            inboxWidgetItemForward(context, Intent(shown).putExtra(INBOX_NOTIFICATION_ACCOUNT_EXTRA, "reddit:other")),
        )
    }

    @Test
    fun aRowSubshellDrewStillOpensItsItem() {
        val forward = inboxWidgetItemForward(context, InboxWidgetActions(context).openItem("reddit:me", "t1_a"))!!

        val target = takeInboxNotificationTarget(context, forward)
        assertEquals("reddit:me", target?.accountStableId)
        assertEquals("t1_a", target?.inboxItemId)
    }
}
