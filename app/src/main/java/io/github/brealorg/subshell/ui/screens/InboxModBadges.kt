package io.github.brealorg.subshell.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import io.github.brealorg.subshell.data.account.RedditModerationUiState
import io.github.brealorg.subshell.data.account.RedditModeratorQueueItem
import io.github.brealorg.subshell.data.account.RedditModeratorQueueList
import io.github.brealorg.subshell.inbox.ModQueueReadMarks
import io.github.brealorg.subshell.inbox.unreadQueueItems

/** INBOXSWIPE01: the process's queue read marks; a test provides its own. */
internal val LocalModQueueReadMarks = staticCompositionLocalOf<ModQueueReadMarks?> { null }

@Composable
internal fun rememberModQueueReadMarks(): ModQueueReadMarks =
    LocalModQueueReadMarks.current ?: ModQueueReadMarks.get(LocalContext.current)

/** Whether [state] holds a freshly read aggregate ("mod") queue of [accountStableId]. */
internal fun RedditModerationUiState.holdsReadAggregateQueue(accountStableId: String): Boolean =
    aggregateQueueMatches(accountStableId) &&
        queueList == RedditModeratorQueueList.QUEUE &&
        queueLoaded &&
        !queueLoading &&
        queueFailureKind == null

/** What the queue's badges count for one account. */
internal data class ModQueueUnread(
    val items: List<RedditModeratorQueueItem>,
    val marks: Set<String>,
) {
    val unread: List<RedditModeratorQueueItem> = unreadQueueItems(items, marks)
    val count: Int get() = unread.size
    fun isUnread(item: RedditModeratorQueueItem): Boolean = item in unread
}

/**
 * INBOXSWIPE01_THE_QUEUE_COUNTS_WHAT_IS_NOT_MARKED_READ_V1 (owner 2026-12-16: the Mod tab said
 * nothing until it was opened, then 22): the last aggregate queue [accountStableId] read, less
 * what the moderator marked read. A community's own queue takes the same place in the moderation
 * state, so the count comes from the last aggregate queue read, kept by [ModQueueReadMarks]; until
 * the account's stored marks are read nothing is counted (no flash of a count that then drops).
 */
@Composable
internal fun rememberModQueueUnread(
    accountStableId: String,
    authenticated: Boolean,
    moderationState: RedditModerationUiState,
): ModQueueUnread {
    val marks = rememberModQueueReadMarks()
    val fresh = authenticated && moderationState.holdsReadAggregateQueue(accountStableId)
    LaunchedEffect(marks, accountStableId, authenticated) {
        if (authenticated) marks.ensureLoaded(accountStableId)
    }
    LaunchedEffect(marks, accountStableId, fresh, moderationState.queueItems) {
        if (fresh) marks.queueSeen(accountStableId, moderationState.queueItems)
    }
    val allMarks by marks.marks.collectAsStateWithLifecycle()
    val queues by marks.queues.collectAsStateWithLifecycle()
    val loaded by marks.loaded.collectAsStateWithLifecycle()
    if (!authenticated || accountStableId !in loaded) return ModQueueUnread(emptyList(), emptySet())
    // A queue just read counts at once, before the holder has taken it.
    val items = if (fresh) moderationState.queueItems else queues[accountStableId].orEmpty()
    return ModQueueUnread(items, allMarks[accountStableId].orEmpty())
}
