package io.github.brealorg.subshell.offline

import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommentFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommentLoader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommentResult
import io.github.brealorg.subshell.data.auth.CommunityReadFailure
import io.github.brealorg.subshell.data.auth.OfflineReadTarget
import io.github.brealorg.subshell.data.auth.OfflineSourceReader
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.model.Post
import kotlin.coroutines.cancellation.CancellationException

/** A save that was stopped goes on with the same posts this long; after that they are old news. */
private const val OFFLINE_RESUME_MILLIS = 12L * 60L * 60L * 1_000L

/** Reddit asked this often in a row without an answer: the rest of the list waits. */
private const val OFFLINE_FAILURES_IN_A_ROW = 3

/** Pages read at most; filtered or short pages must not go on for ever. */
private const val OFFLINE_MAX_PAGES = 4

/** What a save came to. [problem] beside posts means the posts are there, not all of their comments. */
internal data class OfflineSourceRun(
    val posts: Int = 0,
    val threads: Int = 0,
    val images: Int = 0,
    val problem: OfflineProblem? = null,
) {
    /**
     * Worth another try in a while, as opposed to tomorrow. REFINE01_A_REFUSED_SAVE_TRIES_AGAIN_AFTER_THE_RATE_WINDOW_V1:
     * a Reddit outage (5xx) is tried again too, as a rate limit is.
     */
    val retryable: Boolean get() =
        problem == OfflineProblem.NO_CONNECTION || problem == OfflineProblem.RATE_LIMIT || problem == OfflineProblem.REDDIT
}

/**
 * OFFLINENIGHT03_A_STOPPED_SAVE_GOES_ON_WHERE_IT_WAS_V1: saves one source. The posts are read and
 * stored first, so they are there whatever happens next, and then each post's Best comments and
 * pictures. What is left is written down after each post ([checkpoint]): Android stops background
 * work after ten minutes, and the next run goes on with what is left instead of from the top.
 *
 * [wanted] is asked before anything is stored: the reader may have removed the source, or the
 * account, while Reddit was answering. A read that failed leaves the copy as it was.
 *
 * OFFLINEREVIEW01_ANOTHER_ACTIVE_ACCOUNT_IS_A_WAIT_NOT_A_SIGN_IN_V1: Reddit is read only for the
 * account in use. A save queued at night that runs after the reader switched accounts ([active]
 * false) comes to nothing and says nothing: the copy stays as it was, no "sign in again".
 */
internal suspend fun saveOfflineSource(
    accountStableId: String,
    sourceKey: String,
    target: OfflineReadTarget,
    postCount: Int,
    keep: OfflineKeep,
    resume: OfflinePending?,
    reader: OfflineSourceReader,
    copies: OfflineCopies,
    commentLoader: AuthenticatedRedditCommentLoader?,
    includeNsfw: Boolean,
    saveImage: suspend (String) -> Boolean,
    wanted: () -> Boolean,
    checkpoint: (OfflinePending) -> Unit,
    active: () -> Boolean = { true },
    progress: (done: Int, total: Int) -> Unit = { _, _ -> },
    recordFailure: (FailureDetails) -> Unit = {},
    nowEpochMillis: () -> Long = System::currentTimeMillis,
): OfflineSourceRun {
    val going = resume?.takeIf { it.postIds.isNotEmpty() && nowEpochMillis() - it.startedAtEpochMillis in 0..OFFLINE_RESUME_MILLIS }
    var pending: OfflinePending
    val posts: List<Post>
    if (going != null) {
        val saved = copies.copy(accountStableId, sourceKey)?.posts.orEmpty().associateBy(Post::id)
        posts = going.postIds.mapNotNull(saved::get)
        pending = going
    } else {
        posts = try {
            if (!active()) return OfflineSourceRun()
            readOfflineSource(accountStableId, target, postCount, reader)
                ?: return if (active()) OfflineSourceRun(problem = OfflineProblem.SIGN_IN) else OfflineSourceRun()
        } catch (failure: CommunityReadFailure) {
            recordFailure(failure.details)
            return OfflineSourceRun(problem = failure.details.offlineProblem())
        }
        if (!wanted()) return OfflineSourceRun()
        val now = nowEpochMillis()
        copies.save(accountStableId, sourceKey, posts, now, keep)
        // Removed between the question and the write: its copy must not outlive it.
        if (!wanted()) {
            copies.remove(accountStableId, sourceKey)
            return OfflineSourceRun()
        }
        pending = OfflinePending(startedAtEpochMillis = now, postIds = posts.map(Post::id))
        checkpoint(pending)
    }
    val total = pending.total
    var failuresInARow = 0
    posts.forEach { post ->
        if (!wanted() || !active()) return OfflineSourceRun()
        progress(total - pending.postIds.size, total)
        if (commentLoader != null && post.comments > 0) {
            val problem = saveThread(accountStableId, post.id, commentLoader)
            if (problem == null) {
                failuresInARow = 0
                pending = pending.copy(threads = pending.threads + 1)
            } else if (problem == OfflineProblem.NO_CONNECTION || problem == OfflineProblem.RATE_LIMIT) {
                failuresInARow += 1
                if (failuresInARow >= OFFLINE_FAILURES_IN_A_ROW || problem == OfflineProblem.RATE_LIMIT) {
                    return OfflineSourceRun(total, pending.threads, pending.images, problem)
                }
            }
        }
        if (includeNsfw || !post.nsfw) {
            offlineImageUris(post, copies.imageTargetWidthPx).forEach { uri ->
                if (attempt { saveImage(uri) } == true) pending = pending.copy(images = pending.images + 1)
            }
        }
        pending = pending.copy(postIds = pending.postIds - post.id)
        checkpoint(pending)
    }
    progress(total, total)
    return OfflineSourceRun(total, pending.threads, pending.images)
}

/** The first [postCount] posts; a later page that fails keeps the earlier ones. Null: cannot read now. */
private suspend fun readOfflineSource(
    accountStableId: String,
    target: OfflineReadTarget,
    postCount: Int,
    reader: OfflineSourceReader,
): List<Post>? {
    val posts = LinkedHashMap<String, Post>()
    var cursor: String? = null
    repeat(OFFLINE_MAX_PAGES) { page ->
        val read = try {
            reader.page(accountStableId, target, cursor, OFFLINE_PAGE_SIZE)
        } catch (failure: CommunityReadFailure) {
            if (page == 0) throw failure
            null
        }
        if (read == null) return if (page == 0) null else posts.values.take(postCount)
        read.posts.forEach { post -> posts.putIfAbsent(post.id, post) }
        cursor = read.nextCursor
        if (cursor == null || posts.size >= postCount) return posts.values.take(postCount)
    }
    return posts.values.take(postCount)
}

private suspend fun saveThread(
    accountStableId: String,
    postId: String,
    loader: AuthenticatedRedditCommentLoader,
): OfflineProblem? {
    val result = attempt { loader.synchronize(accountStableId, postId, RedditCommentSort.BEST) }
        ?: return OfflineProblem.REDDIT
    return when (result) {
        is AuthenticatedRedditCommentResult.Loaded -> null
        is AuthenticatedRedditCommentResult.Failed -> when (result.kind) {
            AuthenticatedRedditCommentFailureKind.TRANSPORT -> OfflineProblem.NO_CONNECTION
            AuthenticatedRedditCommentFailureKind.SESSION ->
                if (result.retryable) OfflineProblem.NO_CONNECTION else OfflineProblem.SIGN_IN
            else -> result.details?.offlineProblem() ?: OfflineProblem.REDDIT
        }
    }
}

/** Null when [block] threw: one thread or picture less, the rest goes on. */
private suspend fun <T : Any> attempt(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

internal fun FailureDetails.offlineProblem(): OfflineProblem = when {
    transportKind != null -> OfflineProblem.NO_CONNECTION
    httpStatusCode == 429 -> OfflineProblem.RATE_LIMIT
    httpStatusCode == 401 -> OfflineProblem.SIGN_IN
    httpStatusCode == 403 || httpStatusCode == 404 -> OfflineProblem.NOT_AVAILABLE
    else -> OfflineProblem.REDDIT
}

private const val OFFLINE_PAGE_SIZE = 50
