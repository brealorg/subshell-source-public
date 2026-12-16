package io.github.brealorg.subshell.communityposts

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.brealorg.subshell.auth.AuthApplicationRuntime
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.account.PostFollowRequest
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommunityNewPostsLoader
import io.github.brealorg.subshell.data.auth.ThreadComment
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostFollowResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostFollowWriter
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.inbox.NotificationLaunchKey
import io.github.brealorg.subshell.inbox.backgroundSyncFailureDetails
import io.github.brealorg.subshell.inbox.mentionHiddenAuthor
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Activity ids of followed posts differ from the same post found by another check. */
internal const val FOLLOWED_POST_THING_PREFIX = "followed:"

internal fun FollowedPostNews.activityEntry(nowEpochMillis: Long) = CommunityActivityEntry(
    stream = CommunityStream.FOLLOWED,
    community = post.community,
    thingId = FOLLOWED_POST_THING_PREFIX + post.postId,
    postId = post.postId,
    title = post.title,
    excerpt = newest?.body?.replace(Regex("\\s+"), " ")?.trim()?.take(COMMUNITY_ACTIVITY_EXCERPT_LENGTH)?.takeIf(String::isNotEmpty),
    author = newest?.author.orEmpty(),
    permalink = post.permalink,
    nsfw = post.nsfw,
    foundAtEpochMillis = nowEpochMillis,
    count = count,
)

/**
 * FOLLOWTHREAD01_A_COMMENT_IS_ANNOUNCED_ONCE_V1: whether a followed post's new comments notify. Not in
 * a muted community, and not where the community's own new-comment notifications are on already.
 */
internal fun followedPostNotifies(
    community: String,
    enabled: Boolean,
    mutedNames: Set<String>,
    watchedForComments: Collection<String>,
): Boolean = enabled &&
    mutedNames.none { it.equals(community, ignoreCase = true) } &&
    watchedForComments.none { it.equals(community, ignoreCase = true) }

internal suspend fun CommunityPostCheckWorker.checkFollowedPosts(
    runtime: AuthApplicationRuntime,
    account: String,
    username: String?,
    watched: List<String>,
    activityGeneration: Long,
    now: Long,
    recordFailure: (FailureDetails) -> Unit,
): FollowedPostCheckRun {
    val none = FollowedPostCheckRun(0, 0, false)
    val loader = runtime.redditCommunityNewPostsLoader ?: return none
    val store = FollowedPostStore(applicationContext)
    val posts = store.posts(account).filter { it.checked }
    if (posts.isEmpty()) return none
    val activity = CommunityActivityStore(applicationContext)
    val muted = activeMutedCommunityNames(applicationContext, account, now)
    val enabled = followedPostNotificationsEnabled(applicationContext)
    val watchedForComments = if (newCommentNotificationsEnabled(applicationContext)) watched else emptyList()
    var row: CommunityActivityEntry? = null
    return try {
        runFollowedPostCheck(
            posts = posts,
            reads = LoaderFollowedPostReads(loader, account, username) { mentionHiddenAuthor(applicationContext, runtime, account) },
            username = username,
            nowEpochMillis = now,
            recordFailure = recordFailure,
            save = { startedFrom, post -> store.saveCheck(account, startedFrom, post) },
            record = { news -> row = activity.recordFollowed(account, news.activityEntry(now), now, activityGeneration) },
            notify = { news ->
                row?.takeIf { followedPostNotifies(news.post.community, enabled, muted, watchedForComments) }
                    ?.let { CommunityPostNotificationCenter.postFollowedPost(applicationContext, account, it) } ?: 0
            },
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        // The communities are still checked.
        recordFailure(backgroundSyncFailureDetails(failure))
        none
    }
}

private class LoaderFollowedPostReads(
    private val loader: AuthenticatedRedditCommunityNewPostsLoader,
    private val account: String,
    private val username: String?,
    private val hidden: suspend () -> (Post) -> Boolean,
) : FollowedPostReads {
    override suspend fun thread(postId: String) = loader.loadFollowedThread(account, postId)

    override suspend fun communityComments(community: String): List<ThreadComment>? = loader.loadThreadComments(account, community)

    override suspend fun ownCommentIds(): Set<String> =
        username?.let { loader.loadOwnCommentIds(account, it) }.orEmpty()

    override suspend fun hiddenAuthor(): (String, String) -> Boolean {
        val hides = hidden()
        return { author, community ->
            hides(
                Post(
                    id = "", community = community, author = author, age = "", title = "",
                    score = 0, comments = 0, kind = PostKind.TEXT,
                ),
            )
        }
    }
}

/**
 * FOLLOWTHREAD01_STOP_FOLLOWING_IS_SENT_ONCE_V1: Reddit is told once; the phone has already stopped.
 * A lost or refused answer is only recorded: the write is never sent again, and a follow Reddit
 * still holds changes nothing here.
 */
internal suspend fun sendPendingUnfollows(
    writer: AuthenticatedPostFollowWriter?,
    store: FollowedPostStore,
    account: String,
    recordFailure: (FailureDetails) -> Unit,
) {
    store.takePendingUnfollows(account).forEach { postId ->
        val result = try {
            writer?.setFollowed(PostFollowRequest(account, "t3_$postId", followed = false))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            recordFailure(backgroundSyncFailureDetails(failure))
            return@forEach
        }
        if (result is AuthenticatedPostFollowResult.Failed) result.failureDetails?.let(recordFailure)
    }
}

/** "Stop following" in a followed post's notification; sealed like every other intent of ours. */
class FollowedPostStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val account = intent.getStringExtra(ACCOUNT_EXTRA) ?: return
        val postId = intent.getStringExtra(POST_EXTRA) ?: return
        val community = intent.getStringExtra(COMMUNITY_EXTRA) ?: return
        if (!NotificationLaunchKey.sealMatches(context, intent.getStringExtra(SEAL_EXTRA), SEAL_PURPOSE, account, postId, community)) return
        val appContext = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                bestEffort { stopFollowingFromNotification(appContext, account, postId, community) }
            } finally {
                pending?.finish()
            }
        }
    }

    internal companion object {
        private const val ACCOUNT_EXTRA = "account"
        private const val POST_EXTRA = "post"
        private const val COMMUNITY_EXTRA = "community"
        private const val SEAL_EXTRA = "seal"
        private const val SEAL_PURPOSE = "followed-post-stop"

        fun intent(context: Context, account: String, entry: CommunityActivityEntry): Intent =
            Intent(context, FollowedPostStopReceiver::class.java)
                .putExtra(ACCOUNT_EXTRA, account)
                .putExtra(POST_EXTRA, entry.postId)
                .putExtra(COMMUNITY_EXTRA, entry.community)
                .putExtra(SEAL_EXTRA, NotificationLaunchKey.seal(context, SEAL_PURPOSE, account, entry.postId, entry.community))

        fun pendingIntent(context: Context, account: String, entry: CommunityActivityEntry): PendingIntent =
            PendingIntent.getBroadcast(
                context.applicationContext,
                "followed_post_stop:$account:${entry.postId}".hashCode(),
                intent(context.applicationContext, account, entry),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}

internal fun stopFollowingFromNotification(context: Context, account: String, postId: String, community: String) {
    FollowedPostStore(context).markUnfollowPending(account, postId)
    forgetFollowedPostNews(context, account, postId, community)
    CommunityPostCheckScheduler.runFollowedPostsNow(context, account)
}

/** The post's Activity row and its notification, once the reader no longer follows it. */
internal fun forgetFollowedPostNews(context: Context, account: String, postId: String, community: String) {
    val now = System.currentTimeMillis()
    val thingId = FOLLOWED_POST_THING_PREFIX + postId
    bestEffort { CommunityActivityStore(context).remove(account, thingId, now) }
    CommunityPostNotificationCenter.cancelEntry(
        context,
        account,
        CommunityActivityEntry(CommunityStream.FOLLOWED, community, thingId, postId, title = "", author = "", foundAtEpochMillis = now),
    )
}

/** REFINE02_A_STOPPED_POST_CAN_BE_FOLLOWED_AGAIN_V1: off the main thread; checked at once. */
internal fun followPostAgain(context: Context, account: String, postId: String) {
    if (FollowedPostStore(context).followAgain(account, postId, System.currentTimeMillis())) {
        CommunityPostCheckScheduler.runFollowedPostsNow(context, account)
    }
}

/** The reader's follow or unfollow, once Reddit has taken it (PostFollowCoordinator). */
internal fun followSettled(context: Context, request: PostFollowRequest) {
    val account = request.accountStableId
    val store = FollowedPostStore(context)
    val postId = followedPostId(request.postFullname)
    if (request.followed) {
        store.follow(account, FollowedPostDetails.followedPost(postId, System.currentTimeMillis()))
        CommunityPostCheckScheduler.runFollowedPostsNow(context, account)
    } else {
        val community = store.posts(account).firstOrNull { it.postId == postId }?.community ?: return
        store.unfollow(account, postId)
        forgetFollowedPostNews(context, account, postId, community)
    }
}
