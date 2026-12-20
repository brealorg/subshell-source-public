package io.github.brealorg.subshell.topics

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import io.github.brealorg.subshell.ui.communityTopicMatch
import java.util.Locale

// ISSUE318_A_COMMUNITY_IS_HIDDEN_BY_WHAT_IT_SAYS_IT_IS_V1 (#318, owner): the
// topic filter hides a community whose own title or short description names
// one of the reader's topics, in feeds that mix communities. Measured before
// building (reports/2026-11-26-random-and-topic-probe.md): Reddit sends that
// text with every post when a listing asks for sr_detail; the sidebar names
// topics in its rules ("no anime") and is not used; Reddit's own category is
// mostly empty.
//
// What a community says about itself is kept here, per name, on this device
// only (never in a backup), so cached feeds are filtered after a restart and
// the settings can show which communities a topic would hide. It is not part
// of the cached post (the cache codec is untouched).
object CommunityTopics {
    const val MAX_COMMUNITIES = 1_000
    const val MAX_TEXT_LENGTH = 200

    /** The texts are written at most this often; a cut-off batch is read again with the next page. */
    const val SAVE_INTERVAL_MS = 30_000L

    /** At most this many names go into one r/all request (ISSUE318_REDDIT_LEAVES_OUT_HIDDEN_COMMUNITIES_V1). */
    const val MAX_EXCLUDED = 400

    /** Measured: 800 names (9 806 characters) got HTTP 414; 400 (4 935) worked. */
    const val MAX_EXCLUDED_CHARACTERS = 4_500

    private val lock = Any()

    // Writes happen under [lock] on a copy; readers (every post on the main thread) read
    // the current copy without the lock.
    // CONTENTFILTERAUDIT01_A_FEED_READS_THE_TEXTS_WITHOUT_WAITING_V1: hides() took the
    // lock record() held while it joined and sealed ~200 KB on IO, and the first call opened
    // the sealed value on the main thread.
    @Volatile
    private var known: Map<String, Known> = emptyMap()

    @Volatile
    private var loaded = false
    private var lastSaveMs = 0L

    /** The exclusions of the r/all paging session in progress, kept while it pages. */
    private val pagingExclusions = LinkedHashMap<String, List<String>>()

    private val writeLock = Any()

    /** Changed since the last write (guarded by [lock]). */
    private var unsaved = false

    /** The clock for the save interval; tests replace it. */
    @Volatile
    var nowMs: () -> Long = System::currentTimeMillis

    /** Where the texts are kept; set by the application, absent in plain tests. */
    @Volatile
    var store: (() -> SharedPreferences)? = null

    @Volatile
    var topics: Set<String> = emptySet()
        private set

    @Volatile
    var exceptions: Set<String> = emptySet()
        private set

    @Volatile
    var joined: Set<String> = emptySet()
        private set

    /** The active account's muted communities, lower case, for [excludedForRequest]. */
    @Volatile
    private var muted: Set<String> = emptySet()

    /** Bumped when texts change or the filter changes, so feeds and settings look again. */
    var revision by mutableIntStateOf(0)
        private set

    /** Whether listings should carry each community's text. */
    val active: Boolean get() = topics.isNotEmpty()

    /** What a community says about itself, and whether Reddit marks it NSFW. */
    data class Known(val text: String, val over18: Boolean = false)

    fun configure(
        topics: Set<String>,
        exceptions: Set<String>,
        joined: Set<String>,
        muted: Collection<String> = emptySet(),
    ) {
        // Not part of the revision: the feed applies the mutes itself.
        this.muted = muted.mapTo(LinkedHashSet()) { it.lowercase(Locale.ROOT) }
        val lowerJoined = joined.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        if (topics == this.topics && exceptions == this.exceptions && lowerJoined == this.joined) return
        this.topics = topics
        this.exceptions = exceptions
        this.joined = lowerJoined
        revision += 1
    }

    /** Keeps what [entries] (name to title + short description) say about themselves. */
    fun record(entries: List<Pair<String, String>>) = recordKnown(entries.map { (name, text) -> name to Known(text) })

    /** As [record], with Reddit's NSFW mark of each community. */
    fun recordKnown(entries: List<Pair<String, Known>>) {
        if (entries.isEmpty()) return
        val due: Boolean
        synchronized(lock) {
            loadLocked()
            val next = LinkedHashMap(known)
            var changed = false
            entries.forEach { (name, entry) ->
                val key = name.lowercase(Locale.ROOT)
                val cleaned = Known(entry.text.replace('\n', ' ').replace('\t', ' ').take(MAX_TEXT_LENGTH), entry.over18)
                // Newest seen last, for the limit and for r/all's "newest first".
                val previous = next.remove(key)
                next[key] = cleaned
                if (previous != cleaned) changed = true
            }
            while (next.size > MAX_COMMUNITIES) next.remove(next.keys.first())
            known = next
            if (changed) unsaved = true
            due = changed && saveIsDueLocked()
            // CONTENTFILTERAUDIT01_ONLY_A_CHANGED_TEXT_REFILTERS_THE_FEED_V1: every page bumped
            // the revision and refiltered the whole loaded feed, even with nothing new.
            if (!changed) return
        }
        if (due) write()
        revision += 1
    }

    /**
     * REVIEW115_WHAT_WAS_READ_IS_KEPT_V1: writes now what [recordKnown] held back, for texts that were
     * asked for one by one and should not be asked for again after a restart.
     */
    fun saveNow() {
        if (synchronized(lock) { unsaved }) write()
    }

    fun text(community: String): String? = entry(community)?.text

    /** Whether Reddit marked [community] NSFW when its text was read (false when unknown). */
    fun isOver18(community: String): Boolean = entry(community)?.over18 == true

    private fun entry(community: String): Known? {
        ensureLoaded()
        return known[community.lowercase(Locale.ROOT)]
    }

    /** The topic of [current] that names [community], ignoring exceptions and membership; null when none. */
    fun matchingTopic(community: String, current: Set<String> = topics): String? {
        if (current.isEmpty()) return null
        return communityTopicMatch(community, text(community), current)
    }

    /**
     * Whether the topic filter hides [community]: a topic names it, it is not
     * one the reader joined, and the reader has not kept it out of the filter.
     * CONTENTFILTERAUDIT01_THE_FIRST_FRAME_FILTERS_WITH_THE_READERS_TOPICS_V1: a feed passes the
     * reader's topics and exceptions from its own state; the configured ones are set only
     * after the first composition, so the first frame showed hidden communities.
     */
    fun hides(
        community: String,
        topics: Set<String> = this.topics,
        exceptions: Set<String> = this.exceptions,
    ): Boolean {
        val name = community.lowercase(Locale.ROOT)
        if (topics.isEmpty() || name in joined || name in exceptions) return false
        // The name keeps its letter case: "LatinoPolitics" is not "no politics".
        return matchingTopic(community, topics) != null
    }

    /** Every community whose text is known, for the settings preview. */
    fun knownTexts(): List<Pair<String, String>> = knownEntries().map { (name, entry) -> name to entry.text }

    /** Every community known, with its NSFW mark. */
    fun knownEntries(): List<Pair<String, Known>> {
        ensureLoaded()
        return known.entries.map { it.key to it.value }
    }

    /**
     * The hidden communities an r/all request leaves out, within Reddit's limits.
     * TOPICSUGGEST02_REDDIT_LEAVES_OUT_MUTED_COMMUNITIES_V1: the muted ones first (Reddit sent their
     * posts and the app threw them away, so a reader with many mutes got thin pages), then those a
     * topic hides, newest seen first.
     * CONTENTFILTERAUDIT01_R_ALL_PAGES_WITH_ONE_EXCLUSION_LIST_V1: a next page (it has a [cursor])
     * keeps the first page's list; names learned meanwhile could leave out the community of the
     * post the next page starts after, and Reddit cannot find that anchor in the narrower listing.
     * REVIEW115_EACH_PAGING_HAS_ITS_OWN_EXCLUSIONS_V1: the list goes with the cursor, so All saved
     * for offline while All is open does not change the open feed's next page.
     */
    fun excludedForRequest(cursor: String? = null): List<String> {
        if (cursor != null) return synchronized(lock) { pagingExclusions[cursor] }.orEmpty()
        ensureLoaded()
        val byTopic = if (topics.isEmpty()) emptyList() else known.keys.reversed().filter(::hides)
        val names = LinkedHashSet(muted).apply { addAll(byTopic) }
        val out = mutableListOf<String>()
        var length = 0
        for (name in names) {
            if (out.size >= MAX_EXCLUDED) break
            // A followed user's "u_name" is a profile, not a community of r/all.
            if (!REDDIT_NAME.matches(name) || name.startsWith("u_")) continue
            if (length + name.length + 1 > MAX_EXCLUDED_CHARACTERS) break
            out += name
            length += name.length + 1
        }
        return out
    }

    /** The page that ends at [nextCursor] was asked for with [excluded]; the next one is too. */
    fun keepExclusions(nextCursor: String?, excluded: List<String>) {
        if (nextCursor == null) return
        synchronized(lock) {
            pagingExclusions.remove(nextCursor)
            pagingExclusions[nextCursor] = excluded
            while (pagingExclusions.size > MAX_CURSORS) pagingExclusions.remove(pagingExclusions.keys.first())
        }
    }

    /** Reads the stored texts now; the application calls it off the main thread at start. */
    fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) { loadLocked() }
    }

    /** For tests: forget everything. */
    fun clear() {
        synchronized(lock) {
            known = emptyMap()
            loaded = false
            lastSaveMs = 0L
            pagingExclusions.clear()
            unsaved = false
        }
        topics = emptySet()
        exceptions = emptySet()
        joined = emptySet()
        muted = emptySet()
    }

    private fun loadLocked() {
        if (loaded) return
        val stored = runCatching { store?.invoke()?.getString(TEXTS_KEY, null) }.getOrNull()
        if (stored != null) {
            val next = LinkedHashMap<String, Known>()
            stored.lineSequence().forEach { line ->
                val fields = line.split('\t')
                val name = fields[0]
                if (name.isNotEmpty() && fields.size >= 2) {
                    next[name] = Known(fields[1], over18 = fields.getOrNull(2) == OVER_18_MARK)
                }
            }
            known = next + known
        }
        loaded = true
    }

    private fun saveIsDueLocked(): Boolean = lastSaveMs == 0L || nowMs() - lastSaveMs >= SAVE_INTERVAL_MS

    private fun encoded(entries: Map<String, Known>): String =
        entries.entries.joinToString("\n") { (name, entry) ->
            if (entry.over18) "$name\t${entry.text}\t$OVER_18_MARK" else "$name\t${entry.text}"
        }

    /**
     * REVIEW115_THE_LAST_WRITE_HAS_THE_NEWEST_TEXTS_V1: one write at a time, each with what is known when
     * its turn comes; a feed's slower write put an older copy over the texts just saved. [lock] is not
     * held while the text is sealed (CONTENTFILTERAUDIT01_A_FEED_READS_THE_TEXTS_WITHOUT_WAITING_V1).
     */
    private fun write() = synchronized(writeLock) {
        val preferences = runCatching { store?.invoke() }.getOrNull() ?: return@synchronized
        val entries = synchronized(lock) {
            unsaved = false
            lastSaveMs = nowMs()
            known
        }
        preferences.edit().putString(TEXTS_KEY, encoded(entries)).apply()
    }

    /** Pages of r/all whose next page may still be asked for. */
    private const val MAX_CURSORS = 100

    private const val OVER_18_MARK = "nsfw"

    const val TEXTS_KEY = "texts.v1"
    const val PREFERENCES_NAME = "subshell_community_topics"

    private val REDDIT_NAME = Regex("[a-z0-9_]{2,21}")
}
