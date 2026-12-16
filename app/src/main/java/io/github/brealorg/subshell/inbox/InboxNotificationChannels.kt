package io.github.brealorg.subshell.inbox

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.model.ActivityKind

/**
 * INBOXCHANNELS01_EACH_INBOX_TYPE_HAS_ITS_OWN_CHANNEL_V1 (#327): replies, mentions, private
 * messages, Reddit notices and Modmail were one Android channel (`subshell_inbox`), so Android's
 * settings could give them only one sound, one importance and one Do Not Disturb choice. Each type
 * now has a channel of its own, as Google asks ("a channel for each type of notification").
 * The in-app switches still decide whether a type is checked and notified; the channel decides
 * how Android shows it.
 */
internal enum class InboxNotificationChannel(
    val id: String,
    val nameRes: Int,
    val descriptionRes: Int,
) {
    REPLIES("subshell_inbox_replies", R.string.sw_replies, R.string.sw_post_and_comment_replies),
    MENTIONS("subshell_inbox_mentions", R.string.sw_mentions, R.string.sw_username_mentions),
    PRIVATE_MESSAGES("subshell_inbox_messages", R.string.sw_private_messages, R.string.sw_reddit_messages),
    REDDIT_NOTICES("subshell_inbox_notices", R.string.sw_reddit_notices, R.string.sw_system_messages),
    MODMAIL("subshell_inbox_modmail", R.string.sw_modmail, R.string.sw_moderator_conversations),
}

internal fun inboxNotificationChannelFor(kind: ActivityKind): InboxNotificationChannel = when (kind) {
    ActivityKind.REPLY,
    ActivityKind.POST_REPLY,
    -> InboxNotificationChannel.REPLIES

    ActivityKind.MENTION -> InboxNotificationChannel.MENTIONS
    ActivityKind.MESSAGE -> InboxNotificationChannel.PRIVATE_MESSAGES
    ActivityKind.MOD -> InboxNotificationChannel.REDDIT_NOTICES
    // Never notified by the Inbox check (ISSUE322); a channel is still named so the
    // mapping is total.
    ActivityKind.COMMUNITY_POSTS,
    ActivityKind.COMMUNITY_COMMENTS,
    -> InboxNotificationChannel.REPLIES
}

/** The one channel every Inbox type shared before #327. */
internal const val LEGACY_INBOX_NOTIFICATION_CHANNEL_ID = "subshell_inbox"

/**
 * INBOXCHANNELS01_A_NEW_CHANNEL_STARTS_WITH_THE_READERS_OLD_CHOICES_V1: a reader who silenced or
 * blocked the shared Inbox channel, or gave it a sound, gets the same on each new channel; only a
 * channel not made yet is made (Android lets an app set a channel's behaviour only when it is
 * created). INBOXCHANNELS01_THE_OLD_CHANNEL_GOES_WHEN_NOTHING_IS_SHOWN_ON_IT_V1: deleting a channel
 * takes its notifications away, so the old channel is deleted only once none of them is shown;
 * until then they stay as they were. Conversations a reader set apart under the old channel
 * (Android 11+) are made again under Private messages with the same importance and sound.
 */
internal object InboxNotificationChannels {
    fun ensure(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        val legacy = channelOrNull(manager, LEGACY_INBOX_NOTIFICATION_CHANNEL_ID)
        var messagesMade = false
        InboxNotificationChannel.entries.forEach { channel ->
            val existing = channelOrNull(manager, channel.id)
            if (existing == null) messagesMade = messagesMade || channel == InboxNotificationChannel.PRIVATE_MESSAGES
            // An existing channel is sent again with the importance it has, so only its name
            // and description follow the app's language; a lower importance would be applied.
            bestEffort {
                manager.createNotificationChannel(
                    NotificationChannel(
                        channel.id,
                        appContext.getString(channel.nameRes),
                        existing?.importance ?: legacy?.importance ?: NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        description = appContext.getString(channel.descriptionRes)
                        if (existing == null) legacy?.let(::copyBehaviourFrom)
                    },
                )
            }
        }
        if (legacy == null) return
        if (messagesMade) moveConversations(manager, appContext)
        val shownOnLegacy = runCatching {
            manager.activeNotifications.any { shown ->
                shown.notification.channelId == LEGACY_INBOX_NOTIFICATION_CHANNEL_ID
            }
        }.getOrDefault(true)
        if (!shownOnLegacy) {
            bestEffort { manager.deleteNotificationChannel(LEGACY_INBOX_NOTIFICATION_CHANNEL_ID) }
        }
    }

    /**
     * INBOXCHANNELS01_AN_UPDATE_MOVES_THE_CHANNELS_AT_THE_FIRST_START_V1 (found on the Pixel 11):
     * the background check is periodic work, which WorkManager runs no earlier than its schedule,
     * so after an update Android's settings showed only the shared channel for up to 15 minutes.
     * Every process start moves a reader who has it; one who never had Inbox notifications gets
     * no channel.
     */
    fun moveFromTheSharedChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return
        if (channelOrNull(manager, LEGACY_INBOX_NOTIFICATION_CHANNEL_ID) == null) return
        ensure(context)
    }

    /**
     * INBOXCHANNELS01_A_TYPE_ANDROID_BLOCKS_SAYS_SO_V1: which of [ids] the reader turned off in
     * Android's settings; a channel not made yet is not off.
     */
    fun blockedChannelIds(context: Context, ids: Collection<String>): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return emptySet()
        val manager = context.applicationContext.getSystemService(NotificationManager::class.java)
            ?: return emptySet()
        return ids.filterTo(linkedSetOf()) { id ->
            channelOrNull(manager, id)?.importance == NotificationManager.IMPORTANCE_NONE
        }
    }

    private fun channelOrNull(manager: NotificationManager, id: String): NotificationChannel? =
        runCatching { manager.getNotificationChannel(id) }.getOrNull()

    private fun moveConversations(manager: NotificationManager, context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val conversations = runCatching {
            manager.notificationChannels.filter { channel ->
                channel.parentChannelId == LEGACY_INBOX_NOTIFICATION_CHANNEL_ID &&
                    !channel.conversationId.isNullOrBlank()
            }
        }.getOrDefault(emptyList())
        conversations.forEach { old ->
            val conversationId = old.conversationId ?: return@forEach
            bestEffort {
                manager.createNotificationChannel(
                    NotificationChannel(
                        "${InboxNotificationChannel.PRIVATE_MESSAGES.id}:$conversationId",
                        old.name ?: context.getString(InboxNotificationChannel.PRIVATE_MESSAGES.nameRes),
                        old.importance,
                    ).apply {
                        setConversationId(InboxNotificationChannel.PRIVATE_MESSAGES.id, conversationId)
                        copyBehaviourFrom(old)
                    },
                )
            }
        }
    }
}

private fun NotificationChannel.copyBehaviourFrom(old: NotificationChannel) {
    setSound(old.sound, old.audioAttributes)
    enableVibration(old.shouldVibrate())
    old.vibrationPattern?.let(::setVibrationPattern)
    enableLights(old.shouldShowLights())
    lightColor = old.lightColor
    setShowBadge(old.canShowBadge())
    lockscreenVisibility = old.lockscreenVisibility
    setBypassDnd(old.canBypassDnd())
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setAllowBubbles(old.canBubble())
}
