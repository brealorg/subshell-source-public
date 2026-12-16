package io.github.brealorg.subshell.inbox

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.applock.AppLockSettings
import io.github.brealorg.subshell.applock.AppLockSettingsStore
import io.github.brealorg.subshell.data.account.RedditModmailConversation
import io.github.brealorg.subshell.model.ActivityKind
import io.github.brealorg.subshell.model.InboxItem
import io.github.brealorg.subshell.ui.SubshellSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * INBOXCHANNELS01 (#327): each Inbox type has its own Android channel, a new channel starts with
 * what the reader chose for the shared one, and the shared one goes once nothing is shown on it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InboxChannels01Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val platform get() = context.getSystemService(NotificationManager::class.java)

    private fun item(id: String, kind: ActivityKind) = InboxItem(
        id = id,
        kind = kind,
        title = "Title $id",
        sender = "u/sender",
        age = "now",
        preview = "text $id",
        unread = true,
    )

    private val modmail = RedditModmailConversation(
        id = "abc1",
        communityName = "subshell",
        subject = "A modmail subject",
        participantName = "fixture_user",
        preview = "the modmail text",
        lastUpdatedEpochSeconds = 300L,
        lastUnreadEpochSeconds = 300L,
        latestMessageId = "mabc1",
        unread = true,
        isInternal = false,
        messageCount = 2,
    )

    @Before
    fun allowNotifications() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context.getSharedPreferences("subshell_preferences", Context.MODE_PRIVATE).edit()
            .putBoolean(SubshellSettings.INBOX_NOTIFICATIONS_ENABLED, true)
            .commit()
        context.getSharedPreferences("subshell_inbox_notifications", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun legacyChannel(configure: NotificationChannel.() -> Unit = {}, importance: Int = NotificationManager.IMPORTANCE_DEFAULT) {
        platform.createNotificationChannel(
            NotificationChannel(LEGACY_INBOX_NOTIFICATION_CHANNEL_ID, "Inbox", importance).apply(configure),
        )
    }

    private fun channel(type: InboxNotificationChannel): NotificationChannel? =
        platform.getNotificationChannel(type.id)

    @Test
    fun eachTypeIsPostedOnItsOwnChannel() {
        val items = listOf(
            item("t1_r", ActivityKind.REPLY),
            item("t1_p", ActivityKind.POST_REPLY),
            item("t1_m", ActivityKind.MENTION),
            item("t4_pm", ActivityKind.MESSAGE),
            item("t4_n", ActivityKind.MOD),
        )
        InboxNotificationCenter.postNewEvents(
            context = context,
            accountStableId = "reddit:alice",
            items = items,
            locallySeenIds = emptySet(),
            newEventKeys = items.map(InboxItem::inboxBackgroundEventKey),
        )
        InboxNotificationCenter.postNewModmailEvents(
            context = context,
            accountStableId = "reddit:alice",
            conversations = listOf(modmail),
            newEventKeys = listOf(modmail.modmailBackgroundEventKey()),
        )

        val channels = shadowOf(platform).allNotifications.map { it.channelId }.sorted()
        assertEquals(
            listOf(
                "subshell_inbox_mentions",
                "subshell_inbox_messages",
                "subshell_inbox_modmail",
                "subshell_inbox_notices",
                "subshell_inbox_replies",
                "subshell_inbox_replies",
            ),
            channels,
        )
        assertEquals("Modmail", channel(InboxNotificationChannel.MODMAIL)!!.name.toString())
        assertEquals("Moderator conversations", channel(InboxNotificationChannel.MODMAIL)!!.description)
        assertNull(platform.getNotificationChannel(LEGACY_INBOX_NOTIFICATION_CHANNEL_ID))
    }

    @Test
    fun aNewChannelStartsWithTheReadersChoicesForTheSharedOne() {
        legacyChannel(
            importance = NotificationManager.IMPORTANCE_LOW,
            configure = {
                setSound(null, null)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 40, 80, 40)
                setShowBadge(false)
            },
        )

        InboxNotificationCenter.ensureChannel(context)

        InboxNotificationChannel.entries.forEach { type ->
            val made = requireNotNull(channel(type)) { type.name }
            assertEquals(type.name, NotificationManager.IMPORTANCE_LOW, made.importance)
            assertNull(type.name, made.sound)
            assertEquals(type.name, true, made.shouldVibrate())
            assertEquals(type.name, listOf(0L, 40L, 80L, 40L), made.vibrationPattern?.toList())
            assertEquals(type.name, false, made.canShowBadge())
        }
        assertNull("nothing was shown on it, so it goes", platform.getNotificationChannel(LEGACY_INBOX_NOTIFICATION_CHANNEL_ID))
    }

    @Test
    fun aBlockedSharedChannelLeavesEveryTypeBlocked() {
        legacyChannel(importance = NotificationManager.IMPORTANCE_NONE)

        InboxNotificationCenter.ensureChannel(context)

        InboxNotificationChannel.entries.forEach { type ->
            assertEquals(type.name, NotificationManager.IMPORTANCE_NONE, channel(type)!!.importance)
        }
        assertEquals(
            InboxNotificationChannel.entries.map { it.id }.toSet(),
            InboxNotificationChannels.blockedChannelIds(context, InboxNotificationChannel.entries.map { it.id }),
        )
    }

    @Test
    fun theSharedChannelStaysWhileANotificationIsShownOnIt() {
        legacyChannel()
        val old = NotificationCompat.Builder(context, LEGACY_INBOX_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_subshell)
            .setContentText("shown before the update")
            .build()
        platform.notify("old", 7, old)

        InboxNotificationCenter.ensureChannel(context)

        assertNotNull("deleting it would take the shown one away", platform.getNotificationChannel(LEGACY_INBOX_NOTIFICATION_CHANNEL_ID))
        assertEquals(1, platform.activeNotifications.size)
        InboxNotificationChannel.entries.forEach { assertNotNull(it.name, channel(it)) }

        platform.cancel("old", 7)
        InboxNotificationCenter.ensureChannel(context)

        assertNull(platform.getNotificationChannel(LEGACY_INBOX_NOTIFICATION_CHANNEL_ID))
    }

    @Test
    fun aChannelMadeEarlierKeepsItsImportance() {
        legacyChannel(importance = NotificationManager.IMPORTANCE_HIGH)
        InboxNotificationCenter.ensureChannel(context)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel(InboxNotificationChannel.REPLIES)!!.importance)

        InboxNotificationCenter.ensureChannel(context)

        InboxNotificationChannel.entries.forEach { type ->
            assertEquals(type.name, NotificationManager.IMPORTANCE_HIGH, channel(type)!!.importance)
        }
    }

    @Test
    fun aRedactedCopyStaysOnTheChannelItWasShownOn() {
        val reply = item("t1_r", ActivityKind.REPLY)
        InboxNotificationCenter.postNewEvents(
            context = context,
            accountStableId = "reddit:alice",
            items = listOf(reply),
            locallySeenIds = emptySet(),
            newEventKeys = listOf(reply.inboxBackgroundEventKey()),
        )
        InboxNotificationCenter.postNewModmailEvents(
            context = context,
            accountStableId = "reddit:alice",
            conversations = listOf(modmail),
            newEventKeys = listOf(modmail.modmailBackgroundEventKey()),
        )

        AppLockSettingsStore.write(context, AppLockSettings(enabled = true, hideNotificationContent = true))
        assertEquals(2, InboxNotificationCenter.redactShownNotifications(context))

        val shown = shadowOf(platform).allNotifications
        assertEquals(setOf("subshell"), shown.map { it.extras.getCharSequence("android.title")?.toString() }.toSet())
        assertEquals(
            setOf("subshell_inbox_replies", "subshell_inbox_modmail"),
            shown.map { it.channelId }.toSet(),
        )
    }

    @Test
    fun aStartMovesTheSharedChannelAndMakesNoneForAReaderWithout() {
        InboxNotificationChannels.moveFromTheSharedChannel(context)
        InboxNotificationChannel.entries.forEach { type -> assertNull(type.name, channel(type)) }

        legacyChannel(importance = NotificationManager.IMPORTANCE_LOW)
        InboxNotificationChannels.moveFromTheSharedChannel(context)

        InboxNotificationChannel.entries.forEach { type ->
            assertEquals(type.name, NotificationManager.IMPORTANCE_LOW, channel(type)!!.importance)
        }
        assertNull(platform.getNotificationChannel(LEGACY_INBOX_NOTIFICATION_CHANNEL_ID))
    }
}
