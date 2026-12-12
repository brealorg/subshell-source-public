package io.github.brealorg.subshell.offline

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.brealorg.subshell.data.RedditMainFeed
import io.github.brealorg.subshell.data.account.CustomFeedSummary
import io.github.brealorg.subshell.data.cache.processRuntimeCacheStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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

    /** True while a save runs (as opposed to waiting for Wi-Fi or the charger). */
    open fun saving(): Flow<Boolean> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(OFFLINE_SOURCES_WORK)
            .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }
            .catch { emit(false) }

    suspend fun setEnabled(account: String, enabled: Boolean) {
        if (!enabled) OfflineNight.cancelSources(context)
        change(account) { it.copy(enabled = enabled, waitingFor = emptySet()) }
    }

    suspend fun setKeep(account: String, keep: OfflineKeep) = change(account) { it.copy(keep = keep) }

    suspend fun setPostCount(account: String, key: String, count: Int) =
        change(account) { choices -> choices.changing(key) { it.copy(postCount = count) } }

    suspend fun add(account: String, source: OfflineSource) = change(account) { it.adding(source) }

    /** Off the list first, so a save under way sees it and stores nothing more; then its copy. */
    suspend fun remove(account: String, key: String) {
        change(account) { it.without(key) }
        withContext(io + NonCancellable) {
            copies().remove(account, key)
            OfflineCopiesShown.clear()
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

internal fun mainFeedOfflineSource(feed: RedditMainFeed) = OfflineSource(OfflineSourceKind.MAIN_FEED, feed.name)
internal fun communityOfflineSource(name: String) = OfflineSource(OfflineSourceKind.COMMUNITY, name.removePrefix("r/"))
internal fun customFeedOfflineSource(feed: CustomFeedSummary) =
    OfflineSource(OfflineSourceKind.CUSTOM_FEED, feed.path, label = feed.displayName)
