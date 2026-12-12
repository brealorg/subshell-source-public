package io.github.brealorg.subshell.communityposts

import android.content.Context
import android.content.SharedPreferences
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * ISSUE322_WHAT_A_WATCHED_COMMUNITY_BROUGHT_IS_KEPT_V1 (#322): every new post or
 * comment the community check found, per account, so Inbox › Activity can list it
 * after its notification is gone (or when notifications are off). One sealed value
 * per account beside what was seen (`activity.<account digest>`), device-local and
 * never in a backup; entries within [MAX_AGE_MILLIS] are kept, bounded as [bounded] says.
 */
internal class CommunityActivityStore(
    private val preferences: SharedPreferences,
) {
    constructor(context: Context) : this(
        SealedKeysPreferences.named(context.applicationContext, COMMUNITY_POST_SEEN_PREFERENCES),
    )

    /**
     * Keeps what [found] lists, found at [nowEpochMillis]; an id already kept stays as it was.
     *
     * SEC322REVIEW01_A_CHECK_DURING_A_LOGOUT_WRITES_NOTHING_BACK_V1: a check passes the
     * [accountGeneration] it read when it started; once a logout has forgotten the account since,
     * nothing is written (the check and the logout's forget take the same lock).
     */
    fun record(
        accountStableId: String,
        found: List<CommunityActivityEntry>,
        nowEpochMillis: Long,
        startedAtGeneration: Long? = null,
    ) {
        if (found.isEmpty()) return
        val stillOurs = { startedAtGeneration == null || generationLocked(accountStableId) == startedAtGeneration }
        update(accountStableId, nowEpochMillis, guard = stillOurs) { entries ->
            val known = entries.mapTo(hashSetOf()) { it.thingId }
            entries + found.filter { it.thingId !in known }
        }
    }

    /**
     * FOLLOWTHREAD01_ONE_ROW_PER_FOLLOWED_POST_V1: [found] replaces the post's earlier row; comments
     * not read yet are counted on. Returns the row as kept, or null when the account is gone.
     */
    fun recordFollowed(
        accountStableId: String,
        found: CommunityActivityEntry,
        nowEpochMillis: Long,
        startedAtGeneration: Long? = null,
    ): CommunityActivityEntry? {
        var kept: CommunityActivityEntry? = null
        val stillOurs = { startedAtGeneration == null || generationLocked(accountStableId) == startedAtGeneration }
        update(accountStableId, nowEpochMillis, guard = stillOurs) { entries ->
            val unread = entries.firstOrNull { it.thingId == found.thingId && !it.read }?.count ?: 0
            val row = found.copy(count = (found.count ?: 0) + unread)
            kept = row
            entries.filterNot { it.thingId == found.thingId } + row
        }
        return kept
    }

    /** FOLLOWTHREAD01: the reader stopped following [thingId]'s post. */
    fun remove(accountStableId: String, thingId: String, nowEpochMillis: Long) {
        update(accountStableId, nowEpochMillis) { entries -> entries.filterNot { it.thingId == thingId } }
    }

    fun entries(accountStableId: String, nowEpochMillis: Long): List<CommunityActivityEntry> =
        bounded(read(accountStableId), nowEpochMillis)

    /** Marks [thingIds] read (an entry opened from Activity, its notification or anywhere else). */
    fun markRead(accountStableId: String, thingIds: Collection<String>, nowEpochMillis: Long) {
        if (thingIds.isEmpty()) return
        val ids = thingIds.toHashSet()
        update(accountStableId, nowEpochMillis) { entries ->
            entries.map { entry -> if (entry.thingId in ids && !entry.read) entry.copy(read = true) else entry }
        }
    }

    /**
     * POSTMENTION02_ONE_POST_IS_READ_EVERYWHERE_V1: the entries of the same posts in another post
     * stream (a watched community's new post and a mention of it), so reading one reads both.
     */
    fun samePostEntries(
        accountStableId: String,
        entries: List<CommunityActivityEntry>,
        nowEpochMillis: Long,
    ): List<CommunityActivityEntry> {
        val posts = entries.filter { it.stream != CommunityStream.COMMENTS }.mapTo(hashSetOf()) { it.postId.lowercase() }
        if (posts.isEmpty()) return entries
        val known = entries.mapTo(hashSetOf()) { it.thingId }
        return entries + entries(accountStableId, nowEpochMillis).filter { entry ->
            entry.stream != CommunityStream.COMMENTS && entry.postId.lowercase() in posts && entry.thingId !in known
        }
    }

    /** Mark all read in Inbox includes these. */
    fun markAllRead(accountStableId: String, nowEpochMillis: Long) {
        update(accountStableId, nowEpochMillis) { entries -> entries.map { it.copy(read = true) } }
    }

    /** NOTIFAUDIT01_LOGOUT_FORGETS_COMMUNITY_NOTIFICATIONS_V1, for what was found too. */
    fun forgetAccount(accountStableId: String) {
        synchronized(lock) {
            val id = accountStableId.trim()
            generations[id] = (generations[id] ?: 0L) + 1
            preferences.edit().remove(accountKey(accountStableId)).apply()
        }
        bump()
    }

    private fun update(
        accountStableId: String,
        nowEpochMillis: Long,
        guard: () -> Boolean = { true },
        change: (List<CommunityActivityEntry>) -> List<CommunityActivityEntry>,
    ) {
        synchronized(lock) {
            if (!guard()) return
            val before = read(accountStableId)
            val after = bounded(change(before), nowEpochMillis)
            if (after == before) return
            val key = accountKey(accountStableId)
            if (after.isEmpty()) {
                preferences.edit().remove(key).apply()
            } else {
                preferences.edit().putString(key, json.encodeToString(SERIALIZER, after)).apply()
            }
        }
        bump()
    }

    private fun read(accountStableId: String): List<CommunityActivityEntry> {
        val text = runCatching { preferences.getString(accountKey(accountStableId), null) }.getOrNull()
            ?: return emptyList()
        return runCatching { json.decodeFromString(SERIALIZER, text) }.getOrDefault(emptyList())
    }

    /**
     * SEC322REVIEW01_ONE_BUSY_STREAM_NEVER_PUSHES_OUT_THE_OTHERS_V1: at most
     * [MAX_ENTRIES_PER_COMMUNITY_STREAM] per stream and community, so one busy comment stream
     * cannot push a mention or another community's posts out; past [MAX_ENTRIES] in all, read
     * entries go before unread ones, oldest first.
     */
    private fun bounded(entries: List<CommunityActivityEntry>, nowEpochMillis: Long): List<CommunityActivityEntry> {
        val fresh = entries
            .filter { nowEpochMillis - it.foundAtEpochMillis <= MAX_AGE_MILLIS }
            .sortedByDescending { it.foundAtEpochMillis }
        val perStream = fresh
            .groupBy { it.stream to it.community.lowercase() }
            .values
            .flatMap { it.take(MAX_ENTRIES_PER_COMMUNITY_STREAM) }
        if (perStream.size <= MAX_ENTRIES && perStream.size == fresh.size) return fresh
        val kept = perStream
            .sortedWith(compareBy<CommunityActivityEntry> { it.read }.thenByDescending { it.foundAtEpochMillis })
            .take(MAX_ENTRIES)
            .mapTo(hashSetOf()) { it.thingId }
        return fresh.filter { it.thingId in kept }
    }

    private fun accountKey(accountStableId: String): String =
        ACTIVITY_KEY_PREFIX + communityAccountKey(accountStableId)

    companion object {
        const val MAX_ENTRIES = 500
        const val MAX_ENTRIES_PER_COMMUNITY_STREAM = 100
        const val MAX_AGE_MILLIS = 30L * 24 * 60 * 60 * 1000

        private val lock = Any()
        private val json = Json { ignoreUnknownKeys = true }
        private val SERIALIZER = ListSerializer(CommunityActivityEntry.serializer())
        private val mutableRevision = MutableStateFlow(0L)
        private val generations = HashMap<String, Long>()

        /** How many times this process forgot [accountStableId]: a check reads it when it starts. */
        fun accountGeneration(accountStableId: String): Long = synchronized(lock) { generationLocked(accountStableId) }

        private fun generationLocked(accountStableId: String): Long = generations[accountStableId.trim()] ?: 0L

        /** Bumped on every change in this process, so an open Inbox reads the store again. */
        val revision: StateFlow<Long> = mutableRevision.asStateFlow()

        private fun bump() {
            mutableRevision.value += 1
        }
    }
}

/** One post or comment a watched community brought. */
@Serializable
internal data class CommunityActivityEntry(
    val stream: CommunityStream,
    val community: String,
    /** The post's id (no t3_) or the comment's fullname (t1_…): unique per account. */
    val thingId: String,
    /** The post the entry opens (its own id for a post). */
    val postId: String,
    /** The post's title (for a comment, the post it is on). */
    val title: String,
    /** A comment's text, cut short; null for a post. */
    val excerpt: String? = null,
    val author: String,
    val permalink: String? = null,
    val nsfw: Boolean = false,
    /** When the check found it: the rows are grouped per community and check. */
    val foundAtEpochMillis: Long,
    val read: Boolean = false,
    /** FOLLOWTHREAD01: how many new comments a followed post's row stands for; null elsewhere. */
    val count: Int? = null,
)

/** The sealed value per account in the seen file (SealedKeysPreferences seals this prefix too). */
internal const val ACTIVITY_KEY_PREFIX = "activity."

/** A comment's text as kept: one line, at most this long. */
internal const val COMMUNITY_ACTIVITY_EXCERPT_LENGTH = 200
