package io.github.brealorg.subshell.communityposts

import android.content.Context
import android.content.SharedPreferences
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.model.Post
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Why subshell no longer checks a followed post (Reddit's own follow is left as it is). */
internal enum class FollowedPostStop { LOCKED, ARCHIVED, REMOVED, QUIET, LIMIT }

/**
 * A post that can take new comments again: not archived, not removed.
 * FOLLOWREVIEW02_A_LOCKED_POST_IS_NOT_OFFERED_AGAIN_V1: nor locked, since the first check after
 * Follow again would find it locked and stop it once more.
 */
internal fun FollowedPostStop?.canFollowAgain(): Boolean =
    this == FollowedPostStop.QUIET || this == FollowedPostStop.LIMIT

/**
 * FOLLOWTHREAD01_A_FOLLOWED_POST_IS_KEPT_ON_THE_PHONE_V1: a post the reader followed here, and what
 * the background check knows about its thread. Reddit has no list of followed posts an app can
 * read, so a post followed earlier or on reddit.com is not here.
 */
@Serializable
internal data class FollowedPost(
    /** The post's id, no t3_, lowercase. */
    val postId: String,
    val community: String = "",
    val title: String = "",
    val permalink: String? = null,
    val nsfw: Boolean = false,
    val followedAtEpochMillis: Long,
    /** The highest comment count Reddit gave; null until the first check, which is silent. */
    val commentCount: Long? = null,
    /** The newest comment id (base 36) any check has passed. */
    val watermark: Long? = null,
    val checkedAtEpochMillis: Long? = null,
    val lastCommentAtEpochMillis: Long? = null,
    val quietChecks: Int = 0,
    val nextCheckAtEpochMillis: Long = 0L,
    val stopped: FollowedPostStop? = null,
    /** "Stop following" in the notification: Reddit is told once, then the entry goes. */
    val unfollowPending: Boolean = false,
) {
    val checked: Boolean get() = stopped == null && !unfollowPending
}

/**
 * The posts each account follows here: one sealed value per account beside what its watched
 * communities brought ("activity." is sealed), device-local, never in a backup, gone at logout.
 */
internal class FollowedPostStore(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(
        SealedKeysPreferences.named(context.applicationContext, COMMUNITY_POST_SEEN_PREFERENCES),
    )

    /** Newest follow first, or null when the stored list could not be read (not the same as empty). */
    fun readOrNull(accountStableId: String): List<FollowedPost>? = synchronized(lock) {
        val key = key(accountStableId)
        try {
            val text = preferences.getString(key, null)
                ?: return@synchronized if (preferences.contains(key)) null else emptyList()
            json.decodeFromString(SERIALIZER, text)
        } catch (_: RuntimeException) {
            null
        }
    }

    fun posts(accountStableId: String): List<FollowedPost> =
        readOrNull(accountStableId).orEmpty().filterNot { it.unfollowPending }

    /**
     * FOLLOWTHREAD01_TEN_POSTS_ARE_CHECKED_V1: a follow past [MAX_CHECKED_POSTS] leaves the oldest
     * one on the list, marked [FollowedPostStop.LIMIT]. Following again starts a stopped one again.
     */
    fun follow(accountStableId: String, post: FollowedPost) = update(accountStableId) { posts ->
        val known = posts.firstOrNull { it.postId == post.postId }
        if (known != null && known.checked) return@update posts
        val all = listOf(post) + posts.filterNot { it.postId == post.postId }
        var checked = 0
        all
            .map { entry ->
                if (!entry.checked) return@map entry
                checked += 1
                if (checked > MAX_CHECKED_POSTS) entry.copy(stopped = FollowedPostStop.LIMIT) else entry
            }
            .take(MAX_KEPT_POSTS)
    }

    /**
     * REFINE02_A_STOPPED_POST_CAN_BE_FOLLOWED_AGAIN_V1: a post the check stopped (quiet, locked,
     * pushed out) is still followed on Reddit; it starts again here, with a silent first check,
     * without writing to Reddit. Archived and removed posts take no new comments and stay stopped.
     */
    fun followAgain(accountStableId: String, postId: String, nowEpochMillis: Long): Boolean {
        val known = posts(accountStableId).firstOrNull { it.postId == followedPostId(postId) } ?: return false
        if (!known.stopped.canFollowAgain()) return false
        follow(
            accountStableId,
            known.copy(
                followedAtEpochMillis = nowEpochMillis,
                commentCount = null,
                watermark = null,
                checkedAtEpochMillis = null,
                quietChecks = 0,
                nextCheckAtEpochMillis = 0L,
                stopped = null,
            ),
        )
        return true
    }

    fun unfollow(accountStableId: String, postId: String) = update(accountStableId) { posts ->
        posts.filterNot { it.postId == followedPostId(postId) }
    }

    /** Off the list at once; [takePendingUnfollows] hands it to the one write that tells Reddit. */
    fun markUnfollowPending(accountStableId: String, postId: String) = update(accountStableId) { posts ->
        posts.map { if (it.postId == followedPostId(postId)) it.copy(unfollowPending = true) else it }
    }

    /** Taken before the write, so a worker run again never sends the same one twice. */
    fun takePendingUnfollows(accountStableId: String): List<String> {
        var taken = emptyList<String>()
        update(accountStableId) { posts ->
            taken = posts.filter { it.unfollowPending }.map { it.postId }
            posts.filterNot { it.unfollowPending }
        }
        return taken
    }

    /**
     * What a check learned. False when the post is no longer followed (the reader stopped, or the
     * account logged out, while the check ran): then nothing of it may be kept or shown.
     *
     * FOLLOWREVIEW01_A_CHECK_COUNTS_ONLY_FROM_WHAT_IT_STARTED_WITH_V1: also false when another check
     * saved this post after [startedFrom] was read (the one-time check after a follow can run beside
     * the periodic one); the comments it found are that check's, never counted or notified twice.
     */
    fun saveCheck(accountStableId: String, startedFrom: FollowedPost, post: FollowedPost): Boolean {
        var kept = false
        update(accountStableId) { posts ->
            posts.map { entry ->
                if (entry.postId == post.postId && entry.checked &&
                    entry.followedAtEpochMillis == post.followedAtEpochMillis &&
                    entry.commentCount == startedFrom.commentCount &&
                    entry.watermark == startedFrom.watermark &&
                    entry.checkedAtEpochMillis == startedFrom.checkedAtEpochMillis
                ) {
                    kept = true
                    post
                } else {
                    entry
                }
            }
        }
        return kept
    }

    fun forgetAccount(accountStableId: String) {
        synchronized(lock) { preferences.edit().remove(key(accountStableId)).apply() }
        mutableRevision.value += 1
    }

    private fun update(accountStableId: String, change: (List<FollowedPost>) -> List<FollowedPost>) {
        synchronized(lock) {
            // An unreadable list is not an empty one: nothing is written over it.
            val before = readOrNull(accountStableId) ?: return
            val after = change(before)
            if (after == before) return
            val key = key(accountStableId)
            if (after.isEmpty()) {
                preferences.edit().remove(key).apply()
            } else {
                preferences.edit().putString(key, json.encodeToString(SERIALIZER, after)).apply()
            }
        }
        mutableRevision.value += 1
    }

    private fun key(accountStableId: String) = FOLLOWED_POSTS_KEY_PREFIX + communityAccountKey(accountStableId)

    companion object {
        const val MAX_CHECKED_POSTS = 10
        const val MAX_KEPT_POSTS = 50

        private val lock = Any()
        private val json = Json { ignoreUnknownKeys = true }
        private val SERIALIZER = ListSerializer(FollowedPost.serializer())
        private val mutableRevision = MutableStateFlow(0L)

        /** Bumped on every change in this process. */
        val revision: StateFlow<Long> = mutableRevision.asStateFlow()
    }
}

/** Sealed with the rest of the file's "activity." keys. */
internal const val FOLLOWED_POSTS_KEY_PREFIX = "activity.followed."

internal fun followedPostId(id: String): String = id.trim().removePrefix("t3_").lowercase()

/**
 * The follow write knows only the post's id; what the list shows comes from the post the reader
 * tapped, kept here until Reddit has answered. Lost with the process, the first check reads it.
 */
internal object FollowedPostDetails {
    private const val MAX = 20
    private val posts = LinkedHashMap<String, Post>()

    @Synchronized
    fun remember(post: Post) {
        posts[followedPostId(post.id)] = post
        while (posts.size > MAX) posts.remove(posts.keys.first())
    }

    @Synchronized
    fun followedPost(postFullname: String, nowEpochMillis: Long): FollowedPost {
        val id = followedPostId(postFullname)
        val post = posts[id]
        return FollowedPost(
            postId = id,
            community = post?.community?.removePrefix("r/").orEmpty(),
            title = post?.title.orEmpty(),
            permalink = post?.permalink,
            nsfw = post?.nsfw == true,
            followedAtEpochMillis = nowEpochMillis,
        )
    }
}
