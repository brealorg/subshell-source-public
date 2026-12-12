package io.github.brealorg.subshell.offline

import android.content.Context
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.auth.live03CommentCacheKey
import io.github.brealorg.subshell.data.cache.CachedOfflineCopy
import io.github.brealorg.subshell.data.cache.RoomSubshellCacheStore
import io.github.brealorg.subshell.data.cache.offlineCopyQueryKey
import io.github.brealorg.subshell.data.cache.processRuntimeCacheStore
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.feedImageTargetWidthPx

/** The saved posts and comments of the sources (the cache database) and their pictures (files). */
internal class OfflineCopies(
    private val cache: RoomSubshellCacheStore,
    val images: OfflineImageStore,
    val imageTargetWidthPx: Int,
) {
    fun copy(accountStableId: String, sourceKey: String): CachedOfflineCopy? =
        cache.offlineCopy(offlineCopyQueryKey(accountStableId, sourceKey))

    fun save(accountStableId: String, sourceKey: String, posts: List<Post>, savedAtEpochMillis: Long, keep: OfflineKeep) =
        droppingPictures {
            cache.saveOfflineCopy(
                queryKey = offlineCopyQueryKey(accountStableId, sourceKey),
                posts = posts,
                savedAtEpochMs = savedAtEpochMillis,
                keepSince = keep.keepSince(savedAtEpochMillis),
                threadKey = { postId -> live03CommentCacheKey(accountStableId, postId, RedditCommentSort.BEST) },
            )
        }

    fun expire(accountStableId: String, keepSince: Long) =
        droppingPictures { cache.expireOfflineCopies(accountStableId, keepSince) }

    fun remove(accountStableId: String, sourceKey: String) =
        droppingPictures { cache.removeOfflineCopy(offlineCopyQueryKey(accountStableId, sourceKey)) }

    fun removeAll(accountStableId: String) {
        droppingPictures { cache.removeOfflineCopies(accountStableId) }
        // Also what older versions left, whose pictures no copy names.
        if (cache.offlineCopies().isEmpty()) images.clear()
    }

    /** Text and pictures; the pictures are one store for every account on the phone. */
    fun sizeBytes(accountStableId: String): Long = cache.offlineCopyBytes(accountStableId) + images.sizeBytes()

    /**
     * OFFLINENIGHT02_A_PICTURE_GOES_WITH_ITS_POST_V1: a picture is stored by its address, so it goes
     * when the last saved post that shows it does, whichever account saved it.
     */
    private fun droppingPictures(change: () -> Unit) {
        val before = pictures()
        change()
        if (before.isEmpty()) return
        (before - pictures()).forEach(images::remove)
    }

    private fun pictures(): Set<String> =
        cache.offlineCopies().flatMapTo(hashSetOf()) { copy ->
            copy.posts.flatMap { post -> offlineImageUris(post, imageTargetWidthPx) }
        }

    companion object {
        fun of(context: Context): OfflineCopies = OfflineCopies(
            cache = processRuntimeCacheStore(context.applicationContext),
            images = OfflineImageStore.forContext(context),
            imageTargetWidthPx = feedImageTargetWidthPx(context.applicationContext.resources.displayMetrics),
        )
    }
}
