package io.github.brealorg.subshell.inbox

import android.content.Context
import android.content.SharedPreferences
import io.github.brealorg.subshell.communityposts.COMMUNITY_POST_SEEN_PREFERENCES
import io.github.brealorg.subshell.communityposts.communityAccountKey
import io.github.brealorg.subshell.data.account.RedditModeratorQueueItem
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.bestEffort
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * INBOXSWIPE01_A_QUEUE_ITEM_CAN_BE_MARKED_READ_V1 (owner 2026-12-16): Reddit has no read state
 * for the mod queue (an item stays until someone approves or removes it), so the queue's badge
 * never went away. A moderator marks a queue item read on this phone; it stays in the queue, here
 * and for the other moderators, and only leaves the count.
 *
 * A mark is the item and how many reports it had ([readMark]): a new report makes it unread
 * again. Kept per account, sealed beside what the community checks saw ("seen." is sealed in that
 * file), device-local, never in a backup, forgotten at logout; the newest [MAX_MARKS].
 */
internal class ModQueueReadStore(
    private val preferences: SharedPreferences,
) {
    constructor(context: Context) : this(
        SealedKeysPreferences.named(context.applicationContext, COMMUNITY_POST_SEEN_PREFERENCES),
    )

    fun read(accountStableId: String): Set<String> {
        val text = runCatching { preferences.getString(key(accountStableId), null) }.getOrNull() ?: return emptySet()
        return text.split('\n').filter(String::isNotBlank).toCollection(LinkedHashSet())
    }

    fun save(accountStableId: String, marks: Collection<String>) {
        preferences.edit().putString(key(accountStableId), marks.toList().takeLast(MAX_MARKS).joinToString("\n")).apply()
    }

    fun forgetAccount(accountStableId: String) {
        preferences.edit().remove(key(accountStableId)).apply()
    }

    private fun key(accountStableId: String) = MOD_QUEUE_READ_KEY_PREFIX + communityAccountKey(accountStableId)

    companion object {
        const val MAX_MARKS = 1_000
    }
}

/** The mark that says [this] item, with as many reports as it has now, was read. */
internal fun RedditModeratorQueueItem.readMark(): String = "$fullname:$reportCount"

/** The items of [items] not marked read. */
internal fun unreadQueueItems(items: List<RedditModeratorQueueItem>, marks: Set<String>): List<RedditModeratorQueueItem> =
    items.filterNot { item -> item.readMark() in marks }

/**
 * The read marks of every account this process has asked about, and the last aggregate queue each
 * account loaded ([queueSeen]): a community's own queue takes the same place in the moderation
 * state, so the Inbox and bottom-bar badges count from the last "mod" queue, not whatever list is
 * shown. One per process ([get]); writes go to the store in order, after the account's stored
 * marks were read, so an early mark never overwrites older ones.
 */
internal class ModQueueReadMarks(
    private val store: ModQueueReadStore,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _marks = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val marks: StateFlow<Map<String, Set<String>>> = _marks.asStateFlow()

    private val _queues = MutableStateFlow<Map<String, List<RedditModeratorQueueItem>>>(emptyMap())
    val queues: StateFlow<Map<String, List<RedditModeratorQueueItem>>> = _queues.asStateFlow()

    private val _loaded = MutableStateFlow<Set<String>>(emptySet())

    /** The accounts whose stored marks have been read; before that a count would be wrong. */
    val loaded: StateFlow<Set<String>> = _loaded.asStateFlow()

    private val mutex = Mutex()

    /** Reads [accountStableId]'s stored marks once per process, off the main thread. */
    fun ensureLoaded(accountStableId: String) {
        val account = accountStableId.trim().takeIf(String::isNotEmpty) ?: return
        scope.launch(ioDispatcher) { mutex.withLock { loadLocked(account) } }
    }

    private fun loadLocked(account: String) {
        if (account in _loaded.value) return
        val stored = bestEffortRead(account)
        _marks.update { all -> all + (account to (stored + all[account].orEmpty())) }
        _loaded.update { it + account }
    }

    private fun bestEffortRead(account: String): Set<String> =
        runCatching { store.read(account) }.getOrDefault(emptySet())

    /** The aggregate queue [accountStableId] loaded last; the badges count from it. */
    fun queueSeen(accountStableId: String, items: List<RedditModeratorQueueItem>) {
        val account = accountStableId.trim().takeIf(String::isNotEmpty) ?: return
        if (_queues.value[account] == items) return
        _queues.update { all -> all + (account to items) }
        ensureLoaded(account)
    }

    /** Marks [items] read, or unread again, for [accountStableId]. */
    fun setRead(accountStableId: String, items: Collection<RedditModeratorQueueItem>, read: Boolean) {
        val account = accountStableId.trim().takeIf(String::isNotEmpty) ?: return
        if (items.isEmpty()) return
        val marks = items.map(RedditModeratorQueueItem::readMark)
        val fullnames = items.mapTo(HashSet()) { it.fullname }
        fun apply(current: Set<String>): Set<String> {
            // A read item's older marks (fewer reports) go; unread takes every mark of the item.
            val kept = current.filterTo(LinkedHashSet()) { mark -> mark.substringBefore(':') !in fullnames }
            if (read) kept += marks
            return kept
        }
        _marks.update { all -> all + (account to apply(all[account].orEmpty())) }
        scope.launch(ioDispatcher) {
            mutex.withLock {
                loadLocked(account)
                val current = _marks.value[account].orEmpty()
                bestEffort { store.save(account, current) }
            }
        }
    }

    /** What a logout leaves behind for [accountStableId]: nothing. */
    fun forget(accountStableId: String) {
        val account = accountStableId.trim().takeIf(String::isNotEmpty) ?: return
        _marks.update { it - account }
        _queues.update { it - account }
        scope.launch(ioDispatcher) {
            mutex.withLock {
                _loaded.update { it - account }
                bestEffort { store.forgetAccount(account) }
            }
        }
    }

    companion object {
        @Volatile
        private var shared: Pair<Context, ModQueueReadMarks>? = null

        /** The one for this process's application (a test's new application gets a new one). */
        fun get(context: Context): ModQueueReadMarks {
            val app = context.applicationContext
            shared?.takeIf { it.first === app }?.let { return it.second }
            return synchronized(this) {
                shared?.takeIf { it.first === app }?.second
                    ?: ModQueueReadMarks(ModQueueReadStore(app)).also { shared = app to it }
            }
        }
    }
}

/** Sealed with the rest of the file's "seen." keys. */
internal const val MOD_QUEUE_READ_KEY_PREFIX = "seen.modqueue."
