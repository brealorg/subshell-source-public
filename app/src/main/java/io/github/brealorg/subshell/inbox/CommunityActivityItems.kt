package io.github.brealorg.subshell.inbox

import io.github.brealorg.subshell.communityposts.CommunityActivityEntry
import io.github.brealorg.subshell.communityposts.CommunityStream
import io.github.brealorg.subshell.model.ActivityKind
import io.github.brealorg.subshell.model.InboxItem

/**
 * ISSUE322_ACTIVITY_LISTS_WHAT_WATCHED_COMMUNITIES_BROUGHT_V1 (#322): one row per
 * community and check, as the notifications are grouped, so a busy community does not
 * bury replies. A row is read when every post (or comment) in it is: opened from
 * Activity, its notification, or anywhere else (a post read in a feed counts).
 */
internal data class CommunityActivityGroup(
    val id: String,
    val stream: CommunityStream,
    val community: String,
    val foundAtEpochMillis: Long,
    /** Newest first. */
    val entries: List<CommunityActivityEntry>,
    val unread: Boolean,
)

/** What may show now: rows of a community muted or hidden since, or NSFW while NSFW is off, do not. */
internal data class CommunityActivityRules(
    val showNsfw: Boolean,
    val isCommunityMuted: (String) -> Boolean,
    val isCommunityHidden: (String) -> Boolean,
    /** Post ids (no t3_) read anywhere in the app. */
    val readPostIds: Set<String>,
)

internal fun communityActivityGroups(
    entries: List<CommunityActivityEntry>,
    rules: CommunityActivityRules,
): List<CommunityActivityGroup> =
    entries
        .asSequence()
        .filter { entry -> rules.showNsfw || !entry.nsfw }
        // FOLLOWTHREAD01: a post the reader chose to follow shows in a muted community too.
        .filterNot { entry ->
            (entry.stream != CommunityStream.FOLLOWED && rules.isCommunityMuted(entry.community)) ||
                rules.isCommunityHidden(entry.community)
        }
        .groupBy { entry -> Triple(entry.stream, entry.rowPlace(), entry.foundAtEpochMillis) }
        .map { (key, grouped) ->
            val (stream, community, foundAt) = key
            CommunityActivityGroup(
                id = communityActivityRowId(stream, community, foundAt),
                stream = stream,
                community = grouped.first().community,
                foundAtEpochMillis = foundAt,
                entries = grouped,
                unread = grouped.any { entry -> !entry.isRead(rules.readPostIds) },
            )
        }
        .sortedByDescending { it.foundAtEpochMillis }
        .toList()

/** FOLLOWTHREAD01_ONE_ROW_PER_FOLLOWED_POST_V1: a followed post is its own row, not its community's. */
private fun CommunityActivityEntry.rowPlace(): String =
    if (stream == CommunityStream.FOLLOWED) community.lowercase() + "/" + postId else community.lowercase()

/** The post itself was read before its new comments came, so reading it says nothing about them. */
private val CommunityStream.readWithItsPost: Boolean
    get() = this == CommunityStream.POSTS || this == CommunityStream.MENTIONS

internal fun CommunityActivityEntry.isRead(readPostIds: Set<String>): Boolean =
    read || (stream.readWithItsPost && postId.removePrefix("t3_").lowercase() in readPostIds)

/**
 * The unread entries the store should mark read now:
 * SEC322REVIEW01_A_POST_READ_ELSEWHERE_IS_KEPT_READ_V1: a post (or mention) read anywhere, so
 * clearing the read history or marking the post unread later does not bring the row back;
 * SEC322REVIEW01_AN_OPENED_COMMENT_IS_READ_V1: the comment the post screen has open (a tap on its
 * notification opens its link there), which [readPostIds] never covers;
 * FOLLOWTHREAD01_AN_OPENED_FOLLOWED_POST_IS_READ_V1: the followed post that is open.
 */
internal fun communityActivityReadElsewhere(
    entries: List<CommunityActivityEntry>,
    readPostIds: Set<String>,
    openedCommentId: String?,
    openedPostId: String? = null,
): List<CommunityActivityEntry> {
    val openedPost = openedPostId?.trim()?.removePrefix("t3_")?.lowercase()?.takeIf(String::isNotEmpty)
    val opened = openedCommentId?.trim()?.removePrefix("t1_")?.lowercase()?.takeIf(String::isNotEmpty)
    return entries.filter { entry ->
        !entry.read && (
            entry.isRead(readPostIds) ||
                (opened != null && entry.stream == CommunityStream.COMMENTS && entry.thingId.removePrefix("t1_").lowercase() == opened) ||
                (openedPost != null && entry.stream == CommunityStream.FOLLOWED && entry.postId == openedPost)
            )
    }
}

/** The row as Activity lists it; texts are made where it is drawn (they need resources). */
internal fun CommunityActivityGroup.toInboxItem(): InboxItem {
    val single = entries.singleOrNull()
    return InboxItem(
        id = id,
        // POSTMENTION01: a post naming the account opens its post, as a new post does.
        kind = if (stream == CommunityStream.COMMENTS || stream == CommunityStream.FOLLOWED) ActivityKind.COMMUNITY_COMMENTS else ActivityKind.COMMUNITY_POSTS,
        title = single?.title.orEmpty(),
        sender = single?.author.orEmpty(),
        age = "",
        preview = single?.excerpt.orEmpty(),
        unread = unread,
        targetPostId = single?.postId?.takeIf(String::isNotEmpty),
        targetCommentId = single?.thingId?.takeIf { stream == CommunityStream.COMMENTS },
        createdEpochSeconds = foundAtEpochMillis / 1000,
        subreddit = community,
        postTitle = single?.title,
        contextPermalink = single?.permalink,
    )
}

/** One entry as a row of its own (from a group's list), to open it like a single row. */
internal fun CommunityActivityEntry.toInboxItem(): InboxItem =
    CommunityActivityGroup(
        id = communityActivityRowId(stream, rowPlace(), foundAtEpochMillis) + ":" + thingId,
        stream = stream,
        community = community,
        foundAtEpochMillis = foundAtEpochMillis,
        entries = listOf(this),
        unread = !read,
    ).toInboxItem()

/** The rows the Inbox badge counts: unread, not dismissed, not cleared. */
internal fun communityActivityUnreadCount(
    groups: List<CommunityActivityGroup>,
    dismissedIds: Set<String>,
    clearBoundaryEpochSeconds: Long,
): Int = groups.count { group ->
    group.unread && !group.toInboxItem().hiddenByActivityLifecycle(dismissedIds, clearBoundaryEpochSeconds)
}

internal val ActivityKind.isCommunityActivity: Boolean
    get() = this == ActivityKind.COMMUNITY_POSTS || this == ActivityKind.COMMUNITY_COMMENTS

internal fun communityActivityRowId(stream: CommunityStream, community: String, foundAtEpochMillis: Long): String =
    "$COMMUNITY_ACTIVITY_ID_PREFIX${stream.name.lowercase()}:$community:$foundAtEpochMillis"

/** Local rows never go to Reddit (mark read, read receipts). */
internal fun isCommunityActivityId(id: String): Boolean = id.startsWith(COMMUNITY_ACTIVITY_ID_PREFIX)

private const val COMMUNITY_ACTIVITY_ID_PREFIX = "community-activity:"
