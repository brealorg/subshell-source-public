package io.github.brealorg.subshell.ui.screens

import io.github.brealorg.subshell.communityposts.postPlaceLabel
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.communityposts.CommunityActivityEntry
import io.github.brealorg.subshell.communityposts.CommunityActivityStore
import io.github.brealorg.subshell.communityposts.CommunityPostNotificationCenter
import io.github.brealorg.subshell.communityposts.CommunityStream
import io.github.brealorg.subshell.inbox.CommunityActivityGroup
import io.github.brealorg.subshell.inbox.CommunityActivityRules
import io.github.brealorg.subshell.inbox.communityActivityGroups
import io.github.brealorg.subshell.inbox.communityActivityReadElsewhere
import io.github.brealorg.subshell.inbox.isRead
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.components.CommunityAvatar
import io.github.brealorg.subshell.ui.normalizedPostIdentity
import io.github.brealorg.subshell.ui.shortAge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ISSUE322_ACTIVITY_LISTS_WHAT_WATCHED_COMMUNITIES_BROUGHT_V1: the active signed-in
 * account's rows from what its watched communities brought, read again whenever the
 * store changes in this process or the app comes back (a check may have run).
 */
@Composable
internal fun rememberCommunityActivityGroups(
    state: SubshellState,
    /** Only one caller (the app's badge, always composed) writes read state back to the store. */
    keepsReadState: Boolean = false,
): List<CommunityActivityGroup> {
    val context = LocalContext.current.applicationContext
    val account = state.activeAccountId
    val authenticated = state.activeAccountIsAuthenticated
    val storeRevision by CommunityActivityStore.revision.collectAsStateWithLifecycle()
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumes += 1 }
    var entries by remember(account) { mutableStateOf(emptyList<CommunityActivityEntry>()) }
    LaunchedEffect(account, authenticated, storeRevision, resumes) {
        entries = if (!authenticated) {
            emptyList()
        } else {
            withContext(Dispatchers.IO) {
                runCatching { CommunityActivityStore(context).entries(account, System.currentTimeMillis()) }
                    .getOrDefault(emptyList())
            }
        }
    }
    val readPostIds = state.readPostIds.mapTo(hashSetOf(), ::normalizedPostIdentity)
    val rules = CommunityActivityRules(
        showNsfw = state.showNsfwPosts,
        isCommunityMuted = { name -> state.isCommunityMuted(name) },
        isCommunityHidden = state::isCommunityHidden,
        readPostIds = readPostIds,
    )
    if (keepsReadState && authenticated) {
        val readNow = communityActivityReadElsewhere(
            entries = entries,
            readPostIds = readPostIds,
            openedCommentId = state.activeFeedPostRoute?.focusedCommentId,
            openedPostId = state.activeFeedPostRoute?.postId,
        )
        val readIds = readNow.map { it.thingId }
        LaunchedEffect(account, readIds) {
            if (readNow.isEmpty()) return@LaunchedEffect
            val (comments, posts) = readNow.partition {
                it.stream == CommunityStream.COMMENTS || it.stream == CommunityStream.FOLLOWED
            }
            // A comment or followed post opened from its notification: its notification goes too.
            markCommunityActivityRead(context, account, comments)
            if (posts.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    bestEffort {
                        CommunityActivityStore(context).markRead(account, posts.map { it.thingId }, System.currentTimeMillis())
                    }
                }
            }
        }
    }
    return communityActivityGroups(entries, rules)
}

/** Marks [entries] read for [accountStableId] and takes their notifications away. */
internal suspend fun markCommunityActivityRead(
    context: Context,
    accountStableId: String,
    entries: List<CommunityActivityEntry>,
) {
    if (entries.isEmpty()) return
    withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val store = CommunityActivityStore(context.applicationContext)
        // POSTMENTION02_ONE_POST_IS_READ_EVERYWHERE_V1: a mention and the same post's new-post row.
        val all = runCatching { store.samePostEntries(accountStableId, entries, now) }.getOrDefault(entries)
        bestEffort { store.markRead(accountStableId, all.map { it.thingId }, now) }
        all.forEach { entry -> CommunityPostNotificationCenter.cancelEntry(context, accountStableId, entry) }
    }
}

@Composable
internal fun communityActivityTitle(group: CommunityActivityGroup, communityLabel: String): String =
    when (group.stream) {
        CommunityStream.POSTS -> pluralStringResource(R.plurals.activity_community_new_posts, group.entries.size, group.entries.size, communityLabel)
        CommunityStream.COMMENTS -> pluralStringResource(R.plurals.activity_community_new_comments, group.entries.size, group.entries.size, communityLabel)
        // POSTMENTION01_A_POST_THAT_NAMES_YOU_IS_FOUND_V1; POSTMENTION02_A_MENTION_SAYS_WHO_V1: one
        // names its author; POSTMENTION03_ACTIVITY_LABELS_FOLLOW_THE_READERS_STYLE_V1: the label
        // style the other rows use (subredditLabel shows a profile's u_name as u/name).
        CommunityStream.MENTIONS -> pluralStringResource(
            R.plurals.activity_post_mentions,
            group.entries.size,
            group.entries.size,
            communityLabel,
            "u/${group.entries.first().author}",
        )
        // FOLLOWTHREAD01_ONE_ROW_PER_FOLLOWED_POST_V1
        CommunityStream.FOLLOWED -> group.entries.first().let { entry ->
            val count = entry.count ?: 1
            if (entry.nsfw) {
                pluralStringResource(R.plurals.followed_new_comments_nsfw, count, count)
            } else {
                pluralStringResource(R.plurals.followed_new_comments_in, count, count, entry.title)
            }
        }
    }

/** What a row or a sheet line says about one entry: the notification's rules (no NSFW title). */
@Composable
internal fun communityActivityEntryText(
    entry: CommunityActivityEntry,
    withAuthor: Boolean = true,
    communityLabel: (String) -> String = ::postPlaceLabel,
): String = when (entry.stream) {
    CommunityStream.POSTS -> when {
        entry.nsfw -> stringResource(R.string.notif_community_nsfw_post_title_hidden)
        entry.title.isBlank() -> stringResource(R.string.notif_community_post_without_title)
        else -> entry.title
    }
    CommunityStream.MENTIONS -> {
        val title = when {
            entry.nsfw -> stringResource(R.string.notif_community_nsfw_post_title_hidden)
            entry.title.isBlank() -> stringResource(R.string.notif_community_post_without_title)
            else -> entry.title
        }
        if (withAuthor) stringResource(R.string.activity_post_mention_by, "u/${entry.author}", title) else title
    }
    CommunityStream.COMMENTS -> when {
        entry.nsfw -> stringResource(R.string.notif_community_nsfw_comment_text_hidden)
        else -> stringResource(R.string.notif_community_comment_by_on, "u/${entry.author}", entry.title, entry.excerpt.orEmpty())
    }
    // The title names the post; here its community and the newest comment, when one is known.
    CommunityStream.FOLLOWED -> {
        val place = communityLabel(entry.community)
        if (entry.nsfw || entry.excerpt.isNullOrBlank()) place else "$place · u/${entry.author}: ${entry.excerpt}"
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CommunityActivityRow(
    state: SubshellState,
    group: CommunityActivityGroup,
    read: Boolean,
    age: String,
    selectionMode: Boolean,
    selected: Boolean,
    onToggleSelected: () -> Unit,
    onOpen: () -> Unit,
    onLongPress: () -> Unit,
    // INBOXSWIPE01: the swipe surface takes the outer padding and moves the row.
    modifier: Modifier = Modifier,
) {
    val readStateLabel = stringResource(if (read) R.string.scr_inbox_read else R.string.scr_inbox_unread)
    val hapticFeedback = LocalHapticFeedback.current
    val selectLabel = stringResource(R.string.scr_select_activity)
    val community = state.communityFor(group.community)
    val label = state.subredditLabel(group.community)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = when {
            selectionMode && selected -> MaterialTheme.colorScheme.surfaceContainerHigh
            !read -> MaterialTheme.colorScheme.surfaceContainer
            else -> MaterialTheme.colorScheme.surfaceContainerLow
        },
    ) {
        ListItem(
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    stateDescription = readStateLabel
                    if (selectionMode) this.selected = selected
                }
                .combinedClickable(
                    onClick = { if (selectionMode) onToggleSelected() else onOpen() },
                    onLongClickLabel = selectLabel,
                    onLongClick = {
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        if (selectionMode) onToggleSelected() else onLongPress()
                    },
                ),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = {
                if (selectionMode) {
                    Checkbox(checked = selected, onCheckedChange = { onToggleSelected() })
                } else {
                    Box(modifier = Modifier.size(48.dp)) {
                        if (!read) {
                            Surface(
                                modifier = Modifier.align(Alignment.CenterStart).size(6.dp),
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primary,
                            ) {}
                        }
                        CommunityAvatar(
                            name = group.community,
                            accent = Color(community?.accent ?: DEFAULT_ACTIVITY_ACCENT),
                            iconImageUri = community?.iconImageUri,
                            modifier = Modifier.align(Alignment.CenterEnd).size(40.dp),
                        )
                    }
                }
            },
            content = {
                Text(
                    communityActivityTitle(group, label),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (read) FontWeight.Normal else FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    // POSTMENTION02_A_MENTION_SAYS_WHO_V1: one mention names its author in the title.
                    group.entries.take(3)
                        .map { communityActivityEntryText(it, withAuthor = group.entries.size > 1, communityLabel = state::subredditLabel) }
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                Text(shortAge(age), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            },
        )
    }
}

/**
 * A row with several posts (or comments) opens this list, newest first; a tap opens one
 * and marks it read.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CommunityActivityGroupSheet(
    state: SubshellState,
    group: CommunityActivityGroup,
    onOpen: (CommunityActivityEntry) -> Unit,
    onDismiss: () -> Unit,
) {
    val readPostIds = state.readPostIds.mapTo(hashSetOf(), ::normalizedPostIdentity)
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(modifier = Modifier.navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                communityActivityTitle(group, state.subredditLabel(group.community)),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            LazyColumn {
                items(group.entries, key = { it.thingId }) { entry ->
                    val read = entry.isRead(readPostIds)
                    val readLabel = stringResource(if (read) R.string.scr_inbox_read else R.string.scr_inbox_unread)
                    ListItem(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { stateDescription = readLabel }
                            .combinedClickable(onClick = { onOpen(entry) }),
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        content = {
                            Text(
                                communityActivityEntryText(entry, communityLabel = state::subredditLabel),
                                fontWeight = if (read) FontWeight.Normal else FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        // POSTMENTION02_A_MENTION_SAYS_WHO_V1: a mention's line already names its author.
                        supportingContent = if (entry.stream == CommunityStream.MENTIONS) {
                            null
                        } else {
                            { Text("u/${entry.author}", maxLines = 1) }
                        },
                    )
                }
            }
        }
    }
}

private const val DEFAULT_ACTIVITY_ACCENT = 0xFF6750A4L
