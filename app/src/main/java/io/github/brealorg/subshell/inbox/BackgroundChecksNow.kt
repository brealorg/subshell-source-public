package io.github.brealorg.subshell.inbox

import android.content.Context
import io.github.brealorg.subshell.communityposts.CommunityPostCheckScheduler

/** Which background checks [runBackgroundChecksNow] started. */
internal data class BackgroundChecksStarted(
    val inbox: Boolean,
    val newPosts: Boolean,
)

/**
 * BGCHECKNOW01_A_DEBUG_RUN_DOES_NOT_WAIT_15_MINUTES_V1 (owner 2026-12-18): the Inbox check and the
 * new-post check now, for a notification test, instead of at the next 15-minute run. Each starts
 * only when its periodic work is on for [accountStableId]; nothing is scheduled or turned on here.
 * Reached from debug builds only: Developer tools, and the adb broadcast in the debug source set.
 */
internal fun runBackgroundChecksNow(context: Context, accountStableId: String): BackgroundChecksStarted =
    BackgroundChecksStarted(
        inbox = InboxBackgroundSyncScheduler.runNowIfScheduledFor(context, accountStableId),
        newPosts = CommunityPostCheckScheduler.runNowIfScheduledFor(context, accountStableId),
    )
