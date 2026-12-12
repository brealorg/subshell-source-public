package io.github.brealorg.subshell.communityposts

import io.github.brealorg.subshell.data.auth.CommunityReadFailure
import io.github.brealorg.subshell.data.auth.FollowedThreadRead
import io.github.brealorg.subshell.data.auth.ThreadComment
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.inbox.backgroundSyncFailureDetails
import io.github.brealorg.subshell.inbox.isTransientNetworkFailure
import kotlin.coroutines.cancellation.CancellationException

/** What the check reads; null means this account cannot read now, a failure is thrown. */
internal interface FollowedPostReads {
    suspend fun thread(postId: String): FollowedThreadRead?
    suspend fun communityComments(community: String): List<ThreadComment>?

    /** The bare ids of the reader's own newest comments. */
    suspend fun ownCommentIds(): Set<String>

    /** Whether an author is blocked or filtered, given the thread's community. */
    suspend fun hiddenAuthor(): (author: String, community: String) -> Boolean
}

/** New comments in one followed post, to keep for Activity and perhaps notify. */
internal data class FollowedPostNews(val post: FollowedPost, val count: Int, val newest: ThreadComment?)

internal data class FollowedPostCheckRun(val found: Int, val posted: Int, val transientNetworkFailure: Boolean)

/**
 * FOLLOWTHREAD01_NEW_COMMENTS_ARE_COUNTED_BY_REDDIT_V1: a New read of a thread brings every new
 * top-level comment but no new reply in an older branch, however much it reads (measured
 * 2026-12-11: 23 of 23 and 0 of 42). The thread's comment count says how many came; the
 * community's comment stream says who wrote them, read only when the count rose. When the stream
 * reaches back to the last check it is exact; in a busy community the count decides.
 *
 * Comments by the reader or an author they blocked or filtered, replies to the reader and mentions
 * of them (the Inbox brings those) are left out.
 */
internal suspend fun runFollowedPostCheck(
    posts: List<FollowedPost>,
    reads: FollowedPostReads,
    username: String?,
    nowEpochMillis: Long,
    recordFailure: (FailureDetails) -> Unit,
    /** False when the post is no longer followed, or another check saved it since [FollowedPost] was read. */
    save: (startedFrom: FollowedPost, checked: FollowedPost) -> Boolean,
    record: (FollowedPostNews) -> Unit,
    notify: suspend (FollowedPostNews) -> Int,
): FollowedPostCheckRun {
    var found = 0
    var posted = 0
    var transient = false
    suspend fun <T> readOrRecord(onFailure: (FailureDetails) -> Unit = {}, read: suspend () -> T?): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        val details = (failure as? CommunityReadFailure)?.details ?: backgroundSyncFailureDetails(failure)
        if (details.isTransientNetworkFailure()) transient = true
        recordFailure(details)
        onFailure(details)
        null
    }
    val streams = HashMap<String, List<ThreadComment>?>()
    var ownIds: Set<String>? = null
    var hiddenAuthor: ((String, String) -> Boolean)? = null
    posts.filter { it.checked && it.nextCheckAtEpochMillis <= nowEpochMillis }.forEach { followed ->
        var gone = false
        val thread = readOrRecord({ gone = it.httpStatusCode == HTTP_NOT_FOUND }) { reads.thread(followed.postId) }
        if (thread == null) {
            if (gone) {
                val _ = save(followed, followed.copy(stopped = FollowedPostStop.REMOVED, checkedAtEpochMillis = nowEpochMillis))
            }
            return@forEach
        }
        val known = followed.copy(
            community = thread.community,
            title = thread.title,
            permalink = thread.permalink ?: followed.permalink,
            nsfw = thread.nsfw,
            checkedAtEpochMillis = nowEpochMillis,
        )
        val previousCount = followed.commentCount
        // FOLLOWTHREAD01_THE_FIRST_CHECK_IS_SILENT_V1: also one after a week without a check.
        val baseline = previousCount == null ||
            nowEpochMillis - (followed.checkedAtEpochMillis ?: 0L) > COMMUNITY_POST_BASELINE_MAX_AGE_MILLIS
        val topLevelNew = thread.comments.filter { it.newerThan(followed.watermark) }
        val rose = previousCount != null && thread.commentCount > previousCount
        val stream = if (baseline || rose || topLevelNew.isNotEmpty()) {
            streams.getOrLoad(thread.community.lowercase()) {
                readOrRecord { reads.communityComments(thread.community) }
            }
        } else {
            null
        }
        val inThread = stream.orEmpty().filter { it.postId == followed.postId }
        val watermark = (thread.comments + stream.orEmpty()).mapNotNull { it.ordinal }
            .plus(listOfNotNull(followed.watermark)).maxOrNull()
        val stop = thread.stopReason()
        if (baseline) {
            val _ = save(
                followed,
                known.copy(
                    commentCount = thread.commentCount,
                    watermark = watermark,
                    lastCommentAtEpochMillis = nowEpochMillis,
                    quietChecks = 0,
                    nextCheckAtEpochMillis = 0L,
                    stopped = stop,
                ),
            )
            return@forEach
        }
        val new = (topLevelNew + inThread.filter { it.newerThan(followed.watermark) })
            .distinctBy { it.ordinal }
            .sortedByDescending { it.ordinal }
        // The stream reaches back to the last check: it holds every new comment there is.
        val oldestInStream = stream?.mapNotNull { it.ordinal }?.minOrNull()
        val exact = oldestInStream != null && followed.watermark != null && oldestInStream <= followed.watermark
        val total = if (exact) new.size else maxOf(new.size, (thread.commentCount - previousCount).toIntOrZero())
        val shown = if (new.isEmpty()) {
            new
        } else {
            val hides = hiddenAuthor ?: reads.hiddenAuthor().also { hiddenAuthor = it }
            val others = new.filterNot { comment ->
                comment.author.isName(username) ||
                    hides(comment.author, thread.community) ||
                    (username != null && comment.names(username)) ||
                    (comment.topLevel && thread.author.isName(username))
            }
            if (others.any { !it.topLevel } && username != null) {
                val own = ownIds ?: (readOrRecord { reads.ownCommentIds() } ?: emptySet()).also { ownIds = it }
                others.filterNot { !it.topLevel && it.parentId in own }
            } else {
                others
            }
        }
        val count = (total - (new.size - shown.size)).coerceAtLeast(0)
        val quiet = if (total > 0) 0 else followed.quietChecks + 1
        val lastComment = if (total > 0) nowEpochMillis else followed.lastCommentAtEpochMillis ?: followed.followedAtEpochMillis
        val checked = known.copy(
            commentCount = maxOf(previousCount, thread.commentCount),
            watermark = watermark,
            lastCommentAtEpochMillis = lastComment,
            quietChecks = quiet,
            // FOLLOWTHREAD01_A_QUIET_THREAD_IS_READ_ONCE_AN_HOUR_V1
            nextCheckAtEpochMillis = if (quiet >= QUIET_CHECKS_BEFORE_HOURLY) nowEpochMillis + QUIET_CHECK_INTERVAL_MILLIS else 0L,
            stopped = stop
                ?: FollowedPostStop.QUIET.takeIf { nowEpochMillis - lastComment > QUIET_STOP_MILLIS },
        )
        // Saved first: a store that cannot be written never notifies the same comments every run.
        if (!save(followed, checked) || count == 0) return@forEach
        val news = FollowedPostNews(checked, count, shown.firstOrNull())
        found += count
        record(news)
        posted += notify(news)
    }
    return FollowedPostCheckRun(found, posted, transient)
}

private fun FollowedThreadRead.stopReason(): FollowedPostStop? = when {
    removed -> FollowedPostStop.REMOVED
    archived -> FollowedPostStop.ARCHIVED
    locked -> FollowedPostStop.LOCKED
    else -> null
}

private val ThreadComment.ordinal: Long? get() = redditCommentOrdinal(id)

private fun ThreadComment.newerThan(watermark: Long?): Boolean = (ordinal ?: return false) > (watermark ?: return false)

private fun String.isName(username: String?): Boolean =
    !username.isNullOrBlank() && trim().removePrefix("u/").equals(username.trim().removePrefix("u/"), ignoreCase = true)

private fun ThreadComment.names(username: String): Boolean = textNamesUser(body, username)

private fun Long.toIntOrZero(): Int = coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

private const val HTTP_NOT_FOUND = 404
internal const val QUIET_CHECKS_BEFORE_HOURLY = 3

/** A little under an hour, so the fourth 15-minute run is not a minute too early. */
internal const val QUIET_CHECK_INTERVAL_MILLIS = 55L * 60L * 1000L
internal const val QUIET_STOP_MILLIS = 7L * 24L * 60L * 60L * 1000L
