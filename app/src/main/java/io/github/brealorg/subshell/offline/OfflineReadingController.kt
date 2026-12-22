package io.github.brealorg.subshell.offline

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.brealorg.subshell.data.RedditMainFeed
import io.github.brealorg.subshell.data.account.CustomFeedSummary
import io.github.brealorg.subshell.data.cache.processRuntimeCacheStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** What Settings › Offline reading does; the page only shows it. */
internal open class OfflineReadingController(
    private val context: Context,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val copies: () -> OfflineCopies = { OfflineCopies.of(context) },
) {
    private val store by lazy { OfflineChoicesStore(context) }

    /** Null when the stored choices could not be read. */
    suspend fun choices(account: String): OfflineChoices? = withContext(io) { store.readOrNull(account) }

    suspend fun sizeBytes(account: String): Long? = withContext(io) { runCatching { copies().sizeBytes(account) }.getOrNull() }

    /** The account's joined communities as last read from Reddit. */
    suspend fun joinedCommunities(account: String): List<String> = withContext(io) {
        runCatching {
            processRuntimeCacheStore(context).subscriptionSnapshot(account)?.communities.orEmpty()
                .map { it.name.removePrefix("r/") }
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
        }.getOrDefault(emptyList())
    }

    /** REFINE03_A_SAVED_COPY_CAN_BE_OPENED_ON_PURPOSE_V1: the source's copy, or null when none is kept. */
    open suspend fun copy(account: String, sourceKey: String): OfflineCopyShown? = withContext(io) {
        runCatching {
            processRuntimeCacheStore(context)
                .offlineCopy(offlineCopyQueryKeyOf(account, sourceKey))
                ?.takeIf { it.posts.isNotEmpty() }
                ?.let { OfflineCopyShown(it.posts, it.savedAtEpochMs, afterTheFeed = false, chosen = true) }
        }.getOrNull()
    }

    /** True while a save runs (as opposed to waiting for Wi-Fi or the charger). */
    open fun saving(): Flow<Boolean> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(OFFLINE_SOURCES_WORK)
            .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }
            .catch { emit(false) }

    /**
     * REFINE05_SAVE_NOW_SAYS_IT_WAITS_FOR_A_CONNECTION_V1: Save now without a network clears the
     * night's wait reasons and the job waits for one; the page said nothing at all.
     */
    open fun waitingForConnection(): Flow<Boolean> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(OFFLINE_SOURCES_WORK)
            .map { infos ->
                infos.none { it.state == WorkInfo.State.RUNNING } &&
                    infos.any { it.state == WorkInfo.State.ENQUEUED } &&
                    !hasValidatedNetwork()
            }
            .catch { emit(false) }

    private fun hasValidatedNetwork(): Boolean {
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
        return connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    suspend fun setEnabled(account: String, enabled: Boolean) {
        if (!enabled) OfflineNight.cancelSources(context)
        change(account) { it.copy(enabled = enabled, waitingFor = emptySet()) }
    }

    suspend fun setKeep(account: String, keep: OfflineKeep) = change(account) { it.copy(keep = keep) }

    suspend fun setPostCount(account: String, key: String, count: Int) =
        change(account) { choices -> choices.changing(key) { it.copy(postCount = count) } }

    suspend fun add(account: String, source: OfflineSource) = change(account) { it.adding(source) }

    /**
     * Off the list at once, so a save under way sees it and stores nothing more. Its copy goes
     * when [forgetCopy] runs and the source is still off the list: REFINE01_A_REMOVED_SOURCE_CAN_BE_PUT_BACK_V1
     * (a tick in the picker looked reversible but deleted up to 200 posts at once). Returns the
     * source as it was, for [putBack].
     */
    suspend fun remove(account: String, key: String): OfflineSource? {
        val removed = choices(account)?.source(key)
        change(account) { it.without(key) }
        return removed
    }

    /** Undo of [remove]: the source comes back with its counts and its copy. */
    suspend fun putBack(account: String, source: OfflineSource) {
        OfflineRemovalTimers.cancel(account, source.key)
        change(account) { choices -> if (choices.source(source.key) != null) choices else choices.copy(sources = choices.sources + source) }
    }

    /** The copy of a removed source goes, unless it was put back or chosen again meanwhile. */
    suspend fun forgetCopy(account: String, key: String) = withContext(io + NonCancellable) {
        val choices = store.readOrNull(account) ?: return@withContext
        if (choices.source(key) != null) return@withContext
        copies().remove(account, key)
        OfflineCopiesShown.clear()
    }

    /** [remove], then [forgetCopy] once the Undo window has passed, outside any screen. */
    fun forgetCopyLater(account: String, key: String) {
        // OFFLINEREVIEW02_ONLY_THE_LAST_REMOVALS_TIMER_FORGETS_V1: removed, put back and removed
        // again, the first timer must not take the copy while the second Undo is still open.
        val mine = OfflineRemovalTimers.start(account, key)
        val _ = removalScope.launch {
            delay(OFFLINE_REMOVE_UNDO_MILLIS)
            if (OfflineRemovalTimers.finish(account, key, mine)) forgetCopy(account, key)
        }
    }

    /** The choices stay; what was saved goes, pictures too. */
    suspend fun removeAllSaved(account: String) = withContext(io + NonCancellable) {
        OfflineNight.cancelSources(context)
        val _ = store.update(account) { choices ->
            choices.copy(
                waitingFor = emptySet(),
                sources = choices.sources.filter(OfflineSource::everyNight).map { source ->
                    OfflineSource(source.kind, source.id, source.label, source.postCount)
                },
            )
        }
        copies().removeAll(account)
        OfflineCopiesShown.clear()
    }

    suspend fun saveNow(account: String) = withContext(io) { OfflineNight.saveNow(context, account) }

    private suspend fun change(account: String, change: (OfflineChoices) -> OfflineChoices) = withContext(io + NonCancellable) {
        val _ = store.update(account, change)
        OfflineNight.sync(context, account)
    }
}

/** Android's longest accessibility timeout for a notice with an action is two minutes. */
internal const val OFFLINE_REMOVE_UNDO_MILLIS = 120_000L

private fun offlineCopyQueryKeyOf(account: String, sourceKey: String) =
    io.github.brealorg.subshell.data.cache.offlineCopyQueryKey(account, sourceKey)

internal val removalScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** One per process (each screen and menu makes its own controller): the newest removal's timer per source. */
internal object OfflineRemovalTimers {
    private val current = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val count = java.util.concurrent.atomic.AtomicLong()

    fun start(account: String, key: String): Long = count.incrementAndGet().also { current[name(account, key)] = it }

    /** True only for the newest timer of a source not put back since. */
    fun finish(account: String, key: String, timer: Long): Boolean = current.remove(name(account, key), timer)

    fun cancel(account: String, key: String) {
        val _ = current.remove(name(account, key))
    }

    private fun name(account: String, key: String) = account + "\u0000" + key
}

internal fun mainFeedOfflineSource(feed: RedditMainFeed) = OfflineSource(OfflineSourceKind.MAIN_FEED, feed.name)
internal fun communityOfflineSource(name: String) = OfflineSource(OfflineSourceKind.COMMUNITY, name.removePrefix("r/"))
internal fun customFeedOfflineSource(feed: CustomFeedSummary) =
    OfflineSource(OfflineSourceKind.CUSTOM_FEED, feed.path, label = feed.displayName)
