package io.github.brealorg.subshell.offline

import io.github.brealorg.subshell.data.RepositoryQueryKey
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditFeedTarget
import io.github.brealorg.subshell.data.cache.RoomSubshellCacheStore
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.model.Post
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** The copy a feed shows while Reddit cannot be reached. */
internal data class OfflineCopyShown(
    val posts: List<Post>,
    val savedAtEpochMillis: Long,
    /** The feed itself was read after the copy was saved: it stays first and the copy follows it. */
    val afterTheFeed: Boolean,
)

/**
 * OFFLINENIGHT04_A_FEED_WITHOUT_A_NETWORK_SHOWS_ITS_COPY_V1: a feed whose read never reached Reddit
 * shows its offline copy, until a read does. The stored feed is not written: what the reader had
 * loaded is still there, and is first when it is newer than the copy. Kept for the process, by
 * feed, because a screen leaves composition when a post opens over it.
 */
internal object OfflineCopiesShown {
    private const val MAX_FEEDS = 6
    private val mutableShown = MutableStateFlow<Map<String, OfflineCopyShown>>(emptyMap())
    val shown: StateFlow<Map<String, OfflineCopyShown>> = mutableShown.asStateFlow()

    fun show(feed: RepositoryQueryKey, copy: OfflineCopyShown) =
        mutableShown.update { before ->
            ((before - feed.value) + (feed.value to copy)).entries.toList().takeLast(MAX_FEEDS).associate { it.toPair() }
        }

    fun hide(feed: RepositoryQueryKey) = mutableShown.update { it - feed.value }

    private val started = mutableMapOf<String, Long>()

    /**
     * True the first time [copy] takes the place of [feed]'s posts: the reader's place was in other
     * posts, so the copy starts at its top. Not again on the way back from one of its posts.
     */
    fun startsAtTheTop(feed: RepositoryQueryKey, copy: OfflineCopyShown): Boolean = synchronized(started) {
        !copy.afterTheFeed && started.put(feed.value, copy.savedAtEpochMillis) != copy.savedAtEpochMillis
    }

    /** The copies themselves changed or went (saved again, removed, logged out). */
    fun clear() {
        synchronized(started) { started.clear() }
        mutableShown.value = emptyMap()
    }
}

/** The feed's posts with the copy in its place: instead of older posts, after newer ones. */
internal fun List<Post>.withOfflineCopy(copy: OfflineCopyShown?): List<Post> = when {
    copy == null -> this
    copy.afterTheFeed -> (this + copy.posts).distinctBy(Post::id)
    else -> copy.posts
}

/** What the feed coordinators ask when a read of a feed has ended. */
internal interface OfflineCopyDisplay {
    suspend fun ended(accountStableId: String, sourceKey: String?, feed: RepositoryQueryKey, failure: FailureDetails?, failed: Boolean)
}

internal class CachedOfflineCopyDisplay(
    private val cache: () -> RoomSubshellCacheStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : OfflineCopyDisplay {
    override suspend fun ended(
        accountStableId: String,
        sourceKey: String?,
        feed: RepositoryQueryKey,
        failure: FailureDetails?,
        failed: Boolean,
    ) {
        if (!failed) return OfflineCopiesShown.hide(feed)
        // An answer from Reddit, whatever it says, is not a missing network.
        if (failure?.transportKind == null || sourceKey == null) return
        val shown = try {
            withContext(ioDispatcher) {
                val store = cache()
                val copy = store.offlineCopy(
                    io.github.brealorg.subshell.data.cache.offlineCopyQueryKey(accountStableId, sourceKey),
                )?.takeIf { it.posts.isNotEmpty() } ?: return@withContext null
                val readAt = store.readPostFeedSnapshot(feed)
                    ?.takeIf { it.posts.isNotEmpty() }
                    ?.let { store.queryMetadata(feed)?.lastSuccessfulRefreshEpochMs }
                OfflineCopyShown(copy.posts, copy.savedAtEpochMs, afterTheFeed = readAt != null && readAt >= copy.savedAtEpochMs)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return
        OfflineCopiesShown.show(feed, shown)
    }
}

internal fun offlineCopyDisplay(context: android.content.Context): OfflineCopyDisplay =
    CachedOfflineCopyDisplay(cache = { io.github.brealorg.subshell.data.cache.processRuntimeCacheStore(context) })

/** The source a feed is saved as; a search or a profile is never one. */
internal fun AuthenticatedRedditFeedTarget.offlineSourceKeyOrNull(): String? {
    if (normalizedSearchQuery != null || normalizedUsername != null) return null
    mainFeed?.let { return offlineSourceKey(OfflineSourceKind.MAIN_FEED, it.name) }
    return normalizedCommunityName?.let { offlineSourceKey(OfflineSourceKind.COMMUNITY, it) }
}
