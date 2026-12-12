package io.github.brealorg.subshell.offline

import android.content.Context
import android.content.SharedPreferences
import io.github.brealorg.subshell.communityposts.communityAccountKey
import io.github.brealorg.subshell.data.RedditFeedSort
import io.github.brealorg.subshell.data.RedditMainFeed
import io.github.brealorg.subshell.data.auth.OfflineReadTarget
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How long a saved post is kept, counted from the last time it was saved. */
internal enum class OfflineKeep(val days: Int) { ONE_DAY(1), THREE_DAYS(3), WEEK(7), MONTH(30) }

internal enum class OfflineSourceKind { MAIN_FEED, COMMUNITY, CUSTOM_FEED }

/** Why a source was not saved, or not all of it. */
internal enum class OfflineProblem { NO_CONNECTION, RATE_LIMIT, SIGN_IN, NOT_AVAILABLE, REDDIT }

/** What a save due now is waiting for. */
internal enum class OfflineWait { WIFI, CHARGING }

/** The posts of a started save whose comments and pictures are still to come. */
@Serializable
internal data class OfflinePending(
    val startedAtEpochMillis: Long,
    val postIds: List<String>,
    /** The posts the save started with. */
    val total: Int = postIds.size,
    val threads: Int = 0,
    val images: Int = 0,
)

@Serializable
internal data class OfflineSource(
    val kind: OfflineSourceKind,
    /** A [RedditMainFeed] name, a community name without r/, or a custom feed's path. */
    val id: String,
    /** A custom feed's name; the others are named where they are shown. */
    val label: String = "",
    val postCount: Int = OFFLINE_POST_COUNTS.first(),
    /** False for a feed only saved by hand ("Save for offline"). */
    val everyNight: Boolean = true,
    val savedAtEpochMillis: Long? = null,
    val savedPosts: Int = 0,
    val savedThreads: Int = 0,
    val savedImages: Int = 0,
    val problem: OfflineProblem? = null,
    val pending: OfflinePending? = null,
) {
    /** Names the source's copy in the cache; the same feed written another way is the same source. */
    val key: String get() = offlineSourceKey(kind, id)

    /** Null when the stored id is not a source this version knows. */
    fun readTarget(): OfflineReadTarget? = when (kind) {
        OfflineSourceKind.MAIN_FEED -> RedditMainFeed.entries.firstOrNull { it.name == id }?.let { feed ->
            OfflineReadTarget(mainFeed = feed, sort = if (feed == RedditMainFeed.HOME) RedditFeedSort.BEST else RedditFeedSort.HOT)
        }
        OfflineSourceKind.COMMUNITY -> OfflineReadTarget(communityName = id)
        OfflineSourceKind.CUSTOM_FEED -> OfflineReadTarget(customFeedPath = id)
    }
}

internal fun offlineSourceKey(kind: OfflineSourceKind, id: String): String = when (kind) {
    OfflineSourceKind.MAIN_FEED -> "feed:${id.lowercase()}"
    OfflineSourceKind.COMMUNITY -> "r:${id.trim().removePrefix("r/").lowercase()}"
    OfflineSourceKind.CUSTOM_FEED -> "m:${id.trim().trim('/').lowercase()}"
}

internal val OFFLINE_POST_COUNTS = listOf(25, 50)
internal const val MAX_OFFLINE_SOURCES = 10

/** What an account saves for offline reading, and what came of it. */
@Serializable
internal data class OfflineChoices(
    val enabled: Boolean = false,
    val keep: OfflineKeep = OfflineKeep.WEEK,
    val sources: List<OfflineSource> = emptyList(),
    /** Set while a save is due and the phone lacks something for it; empty otherwise. */
    val waitingFor: Set<OfflineWait> = emptySet(),
) {
    val nightly: List<OfflineSource> get() = sources.filter(OfflineSource::everyNight)
    val due: List<OfflineSource> get() = if (enabled) nightly else emptyList()

    fun source(key: String): OfflineSource? = sources.firstOrNull { it.key == key }

    /** Unchanged when ten are saved every night already. A feed saved by hand keeps its copy. */
    fun adding(source: OfflineSource): OfflineChoices {
        val known = source(source.key)
        if (known?.everyNight == true || nightly.size >= MAX_OFFLINE_SOURCES) return this
        val added = known?.copy(everyNight = true, label = source.label, postCount = source.postCount) ?: source
        return copy(sources = sources.filterNot { it.key == source.key } + added)
    }

    fun without(key: String): OfflineChoices = copy(sources = sources.filterNot { it.key == key })

    fun changing(key: String, change: (OfflineSource) -> OfflineSource): OfflineChoices =
        copy(sources = sources.map { if (it.key == key) change(it) else it })
}

internal fun OfflineKeep.keepSince(nowEpochMillis: Long): Long = nowEpochMillis - days * 24L * 60L * 60L * 1_000L

/**
 * OFFLINENIGHT02_WHAT_IS_SAVED_IS_PRIVATE_V1: one sealed value per account, on this phone only
 * (not in a backup: the copies are not either), gone at logout.
 */
internal class OfflineChoicesStore(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(
        SealedKeysPreferences.named(context.applicationContext, SealedKeysPreferences.OFFLINE_CHOICES_PREFERENCES_NAME),
    )

    /** Null when the stored value could not be read (not the same as no choices). */
    fun readOrNull(accountStableId: String): OfflineChoices? = synchronized(lock) {
        val key = key(accountStableId)
        try {
            val text = preferences.getString(key, null)
                ?: return@synchronized if (preferences.contains(key)) null else OfflineChoices()
            json.decodeFromString(OfflineChoices.serializer(), text)
        } catch (_: RuntimeException) {
            null
        }
    }

    /** The choices after [change], or null when they could not be read; then nothing is written. */
    fun update(accountStableId: String, change: (OfflineChoices) -> OfflineChoices): OfflineChoices? {
        val after = synchronized(lock) {
            val before = readOrNull(accountStableId) ?: return null
            val after = change(before)
            if (after == before) return after
            preferences.edit().putString(key(accountStableId), json.encodeToString(OfflineChoices.serializer(), after)).apply()
            after
        }
        mutableRevision.value += 1
        return after
    }

    fun forgetAccount(accountStableId: String) {
        synchronized(lock) { preferences.edit().remove(key(accountStableId)).apply() }
        mutableRevision.value += 1
    }

    private fun key(accountStableId: String) = "choices." + communityAccountKey(accountStableId)

    companion object {
        private val lock = Any()
        private val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
        private val mutableRevision = MutableStateFlow(0L)

        /** Bumped on every change in this process. */
        val revision: StateFlow<Long> = mutableRevision.asStateFlow()
    }
}
