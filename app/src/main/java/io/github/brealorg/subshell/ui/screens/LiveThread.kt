package io.github.brealorg.subshell.ui.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.account.LiveCommentsRead
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.isMoreRepliesNode
import io.github.brealorg.subshell.ui.LocalLiveThread
import io.github.brealorg.subshell.ui.symbols.Symbols
import kotlinx.coroutines.delay

internal const val LIVE_THREAD_INTERVAL_MS = 15_000L

// About a minute without an answer: a chip that says Live over a thread that is not would be wrong.
private const val LIVE_THREAD_FAILURES = 4

internal enum class LiveThreadStop { RATE_LIMITED, NO_ANSWER }

/**
 * FOLLOWTHREAD02_LIVE_READS_WHILE_THE_THREAD_IS_ON_SCREEN_V1: every 15 seconds while [live] and the
 * screen is shown; leaving the thread or the app stops it. A rate limit stops Live for good.
 */
@Composable
internal fun LiveThreadEffect(
    live: Boolean,
    accountStableId: String,
    postId: String,
    communityName: String,
    onRead: suspend (LiveCommentsRead.Loaded) -> Unit,
    onStopped: (LiveThreadStop) -> Unit,
) {
    val entryPoints = LocalLiveThread.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestOnRead by rememberUpdatedState(onRead)
    val latestOnStopped by rememberUpdatedState(onStopped)
    LaunchedEffect(live, accountStableId, postId, communityName, lifecycle) {
        if (!live) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var failures = 0
            while (true) {
                delay(LIVE_THREAD_INTERVAL_MS)
                when (val read = entryPoints.read(accountStableId, postId, communityName)) {
                    is LiveCommentsRead.Loaded -> {
                        failures = 0
                        latestOnRead(read)
                    }
                    is LiveCommentsRead.Failed -> {
                        failures += 1
                        if (read.rateLimited) {
                            latestOnStopped(LiveThreadStop.RATE_LIMITED)
                            return@repeatOnLifecycle
                        }
                        if (failures >= LIVE_THREAD_FAILURES) {
                            latestOnStopped(LiveThreadStop.NO_ANSWER)
                            return@repeatOnLifecycle
                        }
                    }
                }
            }
        }
    }
}

/**
 * FOLLOWTHREAD02_ONLY_A_COMMENT_WITH_A_PLACE_IS_COUNTED_V1: the read comments the thread does not
 * have yet and has a place for: under the post, under a loaded comment, or under another new one.
 * A reply whose parent is not loaded is left to the row that loads that branch. [knownIds] are not
 * places: they also name the comments behind such rows (seen on the phone in a thread of 2 840: "4
 * new comments" that a tap could not bring in).
 */
internal fun liveCommentsToAdd(thread: List<Comment>, knownIds: Set<String>, read: Collection<Comment>): List<Comment> {
    val new = read.filterNot { it.id in knownIds }
    if (new.isEmpty()) return emptyList()
    val places = hashSetOf<String>()
    fun collect(comment: Comment) {
        if (comment.isMoreRepliesNode) return
        places += comment.id
        comment.children.forEach(::collect)
    }
    thread.forEach(::collect)
    val added = linkedMapOf<String, Comment>()
    do {
        val found = new.filter { comment ->
            comment.id !in added &&
                comment.parentId != null &&
                (comment.parentId.startsWith("t3_") || comment.parentId in places)
        }
        found.forEach { comment ->
            added[comment.id] = comment
            places += comment.id
        }
    } while (found.isNotEmpty())
    return added.values.toList()
}

/** Stands where the sort is while the thread is live (live is the New sort); a tap turns it off. */
@Composable
internal fun LiveThreadChip(onTurnOff: () -> Unit) {
    FilterChip(
        selected = true,
        onClick = onTurnOff,
        label = { Text(stringResource(R.string.thread_live)) },
        trailingIcon = {
            Icon(
                Symbols.Close,
                contentDescription = stringResource(R.string.thread_live_turn_off),
                modifier = Modifier.size(FilterChipDefaults.IconSize),
            )
        },
    )
}

/** FOLLOWTHREAD02_NEW_COMMENTS_WAIT_FOR_THE_READER_V1 */
@Composable
internal fun LiveNewCommentsRow(count: Int, onShow: () -> Unit) {
    TextButton(onClick = onShow, modifier = Modifier.fillMaxWidth()) {
        Icon(Symbols.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(pluralStringResource(R.plurals.thread_live_new_comments, count, count))
    }
}
