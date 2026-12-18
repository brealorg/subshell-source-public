package io.github.brealorg.subshell.inbox

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.brealorg.subshell.communityposts.COMMUNITY_COMMENTS_NOTIFICATION_CHANNEL_ID
import io.github.brealorg.subshell.communityposts.COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID
import io.github.brealorg.subshell.communityposts.FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID
import io.github.brealorg.subshell.communityposts.POST_MENTIONS_NOTIFICATION_CHANNEL_ID
import io.github.brealorg.subshell.communityposts.followedPostNotificationsEnabled
import io.github.brealorg.subshell.data.diagnostics.NotificationDiagnostics
import io.github.brealorg.subshell.export.REDDIT_EXPORT_CHANNEL_ID
import io.github.brealorg.subshell.offline.OFFLINE_SAVE_CHANNEL_ID
import io.github.brealorg.subshell.update.UpdateNotificationCenter
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * ISSUE272_NOTIFICATION_STATE_IN_THE_REPORT_V1 (#272): reads, when a report
 * is made, everything that decides whether a notification can reach the
 * reader. Blocks on WorkManager, so it runs off the main thread.
 */
internal fun readNotificationDiagnostics(context: Context): NotificationDiagnostics {
    val appContext = context.applicationContext
    val policy = runCatching { InboxNotificationCenter.notificationPolicy(appContext) }.getOrNull()
    return NotificationDiagnostics(
        appNotificationsEnabled = runCatching {
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        }.getOrNull(),
        postPermission = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU -> "not_required"
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED -> "granted"
            else -> "denied"
        },
        inboxNotificationsSetting = inboxNotificationsEnabled(appContext),
        types = if (policy == null) {
            emptyMap()
        } else {
            linkedMapOf(
                "replies" to policy.replies,
                "mentions" to policy.mentions,
                "private_messages" to policy.privateMessages,
                "reddit_notices" to policy.redditNotices,
                "modmail" to policy.modmail,
                // DIAGAUDIT01_POST_MENTIONS_ARE_IN_THE_REPORT_V1: the worker's own switch.
                "post_mentions" to postMentionsEnabled(appContext),
                "followed_posts" to followedPostNotificationsEnabled(appContext),
            )
        },
        channels = notificationChannelImportance(appContext),
        inboxBackgroundWork = runCatching {
            WorkManager.getInstance(appContext)
                .getWorkInfosForUniqueWork(INBOX_BACKGROUND_SYNC_UNIQUE_WORK)
                .get(5, TimeUnit.SECONDS)
                .firstOrNull { !it.state.isFinished }
                ?.state
                ?.workToken()
                ?: "none"
        }.getOrDefault("unknown"),
        backgroundRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { appContext.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted }.getOrNull()
        } else {
            null
        },
        batteryOptimizationIgnored = runCatching {
            appContext.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(appContext.packageName)
        }.getOrNull(),
        standbyBucket = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                standbyBucketToken(appContext.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket)
            }.getOrDefault("unknown")
        } else {
            "unknown"
        },
    )
}

/** Only Subshell's own fixed channel IDs: a conversation channel may carry a name. */
private val DIAGNOSED_CHANNEL_IDS = listOf(
    // INBOXCHANNELS01 (#327): the five Inbox channels and the shared one they replace.
    *InboxNotificationChannel.entries.map { it.id }.toTypedArray(),
    LEGACY_INBOX_NOTIFICATION_CHANNEL_ID,
    COMMUNITY_POSTS_NOTIFICATION_CHANNEL_ID,
    COMMUNITY_COMMENTS_NOTIFICATION_CHANNEL_ID,
    POST_MENTIONS_NOTIFICATION_CHANNEL_ID,
    FOLLOWED_POSTS_NOTIFICATION_CHANNEL_ID,
    UpdateNotificationCenter.CHANNEL_ID,
    OFFLINE_SAVE_CHANNEL_ID,
    REDDIT_EXPORT_CHANNEL_ID,
)

private fun notificationChannelImportance(context: Context): Map<String, String> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return emptyMap()
    val manager = context.getSystemService(NotificationManager::class.java) ?: return emptyMap()
    return DIAGNOSED_CHANNEL_IDS.associateWith { id ->
        when (runCatching { manager.getNotificationChannel(id) }.getOrNull()?.importance) {
            // DIAGNOISE01_AN_UNUSED_CHANNEL_IS_NOT_MISSING_V1: a channel is made with its
            // first notification, so none yet is not a fault.
            // DIAGDETAIL01_A_RETIRED_CHANNEL_READS_REMOVED_V1: the shared Inbox channel #327 replaced
            // is deleted on purpose; its absence is the move done, not a channel to come.
            null -> if (id == LEGACY_INBOX_NOTIFICATION_CHANNEL_ID) "removed" else "not_created_yet"
            NotificationManager.IMPORTANCE_NONE -> "none"
            NotificationManager.IMPORTANCE_MIN -> "min"
            NotificationManager.IMPORTANCE_LOW -> "low"
            NotificationManager.IMPORTANCE_DEFAULT -> "default"
            NotificationManager.IMPORTANCE_HIGH, NotificationManager.IMPORTANCE_MAX -> "high"
            else -> "unknown"
        }
    }
}

private fun WorkInfo.State.workToken(): String = name.lowercase(Locale.ROOT)

@androidx.annotation.RequiresApi(Build.VERSION_CODES.P)
internal fun standbyBucketToken(bucket: Int?): String = when (bucket) {
    UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "active"
    UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "working_set"
    UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "frequent"
    UsageStatsManager.STANDBY_BUCKET_RARE -> "rare"
    45 -> "restricted" // STANDBY_BUCKET_RESTRICTED (API 30)
    else -> "unknown"
}
