package io.github.brealorg.subshell.accountfilter

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import android.content.Context
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.diagnostics.READ_EVENT_ACCOUNT_FACTS_FAILED
import io.github.brealorg.subshell.data.diagnostics.RedditReadDiagnostics
import io.github.brealorg.subshell.data.network.JsonGetRequest
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.reddit.RedditReadListingDto
import io.github.brealorg.subshell.data.network.reddit.accountDataByIds
import io.github.brealorg.subshell.data.network.reddit.redditAccountFullnameOrNull
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.ui.AccountFilter
import io.github.brealorg.subshell.ui.AuthorFacts
import java.io.File
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** One post's author as a listing names it. */
internal data class ListingAuthor(val name: String, val fullname: String?, val distinguished: String?)

/**
 * FEEDFILTER01_ACCOUNTS_IN_ALL_AND_POPULAR_ARE_FILTERED_V1: what Reddit says about the authors
 * of All and Popular, read while a page is fetched so the page is filtered before it is
 * shown (nothing visible is removed later). Public data, kept in memory for a day; a
 * cached page read after a restart has no facts, and its posts are shown until a refresh.
 *
 * FEEDFILTER01_UNKNOWN_IS_SHOWN_V1: a lookup that fails, times out, is skipped for a low
 * budget or leaves an id out gives no facts, and a post without facts is shown.
 */
object AccountFilterFacts {
    const val TTL_MS = 24L * 60L * 60L * 1_000L
    const val MAX_AUTHORS = 5_000
    const val LOOKUP_TIMEOUT_MS = 3_000L

    /** A thread waits less than a feed page: it is opened by a tap. */
    const val COMMENT_LOOKUP_TIMEOUT_MS = 1_500L
    const val COMMENTS_TIMEOUT_MS = 4_000L
    const val COMMENTS_PARALLEL = 6

    /** Below this many requests left in Reddit's window, the per-author check is skipped. */
    const val COMMENTS_MIN_REMAINING = 500

    private val lock = Any()
    private val facts = LinkedHashMap<String, Pair<AuthorFacts, Long>>(64, 0.75f, true)

    /** Authors Reddit marked as admins in a thread (comments carry no admin flag of our own). */
    private val admins: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    @Volatile
    private var store: AccountFactsStore? = null

    @Volatile
    private var storeExecutor: Executor? = null
    private val saveScheduled = AtomicBoolean(false)

    @Volatile
    private var lastFailureReportedAtMs = Long.MIN_VALUE / 2

    /** Pause before a save, so a page's facts are written once. */
    @Volatile
    internal var saveDelayMs = 2_000L

    /** At most one failed-lookup line in the diagnostic report per this long. */
    const val FAILURE_REPORT_INTERVAL_MS = 10L * 60L * 1_000L

    /**
     * FEEDFILTER04_AUTHOR_FACTS_OUTLIVE_A_RESTART_V1: reads the facts kept on the device (off the
     * main thread) and keeps them there from now on. Once per process.
     */
    private val installStarted = AtomicBoolean(false)

    fun install(context: Context) {
        // FEEDFILTERREVIEW01_THE_STORE_IS_OPENED_ONCE_V1: the guard is set before the thread starts.
        if (!installStarted.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "account-facts").apply { isDaemon = true } }
        executor.execute {
            val opened = AccountFactsStore(
                File(File(appContext.noBackupFilesDir, AccountFactsStore.DIRECTORY), AccountFactsStore.FILE_NAME),
                CachePayloadSeal.production(appContext),
            )
            installStore(opened, executor)
        }
    }

    internal fun installStore(opened: AccountFactsStore, executor: Executor) {
        val loaded = opened.read(nowMs(), TTL_MS)
        synchronized(lock) {
            loaded.forEach { entry ->
                val key = userKey(entry.name)
                val known = facts[key]
                if (key.isNotEmpty() && (known == null || known.second < entry.atMs)) facts[key] = entry.facts to entry.atMs
            }
            while (facts.size > MAX_AUTHORS) facts.remove(facts.keys.first())
        }
        storeExecutor = executor
        store = opened
        if (loaded.isNotEmpty()) revision += 1
        // Facts recorded while the file was read are kept too.
        scheduleSave()
    }

    private fun scheduleSave() {
        val executor = storeExecutor ?: return
        if (!saveScheduled.compareAndSet(false, true)) return
        executor.execute {
            bestEffortSleep(saveDelayMs)
            saveScheduled.set(false)
            val now = nowMs()
            val entries = synchronized(lock) {
                facts.entries.filter { (_, value) -> now - value.second <= TTL_MS }
                    .map { (name, value) -> AccountFactsStore.Entry(name, value.first, value.second) }
            }
            store?.write(entries)
        }
    }

    private fun bestEffortSleep(ms: Long) {
        if (ms > 0L) io.github.brealorg.subshell.bestEffort { Thread.sleep(ms) }
    }

    /**
     * FEEDFILTER04_A_FAILED_AUTHOR_LOOKUP_IS_IN_THE_REPORT_V1: [surface] feed or comments; the
     * reason only (timeout, http_<code>, transport, protocol) and how many authors went unknown.
     */
    private fun reportFailure(surface: String, result: NetworkResult<*>?, authors: Int) {
        val now = nowMs()
        if (now - lastFailureReportedAtMs < FAILURE_REPORT_INTERVAL_MS) return
        lastFailureReportedAtMs = now
        val reason = when (result) {
            null -> "timeout"
            is NetworkResult.HttpFailure -> "http_${result.statusCode}"
            is NetworkResult.TransportFailure -> "transport"
            is NetworkResult.ProtocolFailure -> "protocol"
            is NetworkResult.Success -> return
        }
        RedditReadDiagnostics.report(READ_EVENT_ACCOUNT_FACTS_FAILED, "surface" to surface, "reason" to reason, "authors" to authors)
    }

    // FEEDFILTERREVIEW01_WHAT_WAS_SHOWN_OUTLIVES_THE_SCREEN_V1: on a phone Home and a thread leave
    // composition whenever something opens over them, so what they showed is kept here for the
    // process: the post ids a feed showed (per feed and filter) and each thread visit's decisions.
    private val seenPosts = object : LinkedHashMap<String, MutableSet<String>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableSet<String>>?) = size > SEEN_FEEDS
    }
    private val visitDecisions = object : LinkedHashMap<String, MutableMap<String, Boolean>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableMap<String, Boolean>>?) = size > SEEN_VISITS
    }
    private const val SEEN_FEEDS = 8
    private const val SEEN_VISITS = 16

    /** The posts the feed [key] has shown; the account filter never takes one of them away. */
    fun seenPostIds(key: String): MutableSet<String> =
        synchronized(seenPosts) { seenPosts.getOrPut(key) { java.util.concurrent.ConcurrentHashMap.newKeySet() } }

    /** Each comment's decision for the thread visit [key], made once when it is first shown. */
    fun commentDecisions(key: String): MutableMap<String, Boolean> =
        synchronized(visitDecisions) { visitDecisions.getOrPut(key) { java.util.concurrent.ConcurrentHashMap() } }

    /** Whether [name] is the reader. */
    fun isReader(name: String?): Boolean = name != null && ownName.isNotEmpty() && userKey(name) == ownName

    /** FEEDFILTER04: a thread named this author an admin. */
    internal fun noteAdmin(author: String) {
        val key = userKey(author)
        if (key.isNotEmpty()) admins += key
    }

    @Volatile
    var nowMs: () -> Long = System::currentTimeMillis

    @Volatile
    var filter: AccountFilter = AccountFilter()
        private set

    @Volatile
    private var joined: Set<String> = emptySet()

    @Volatile
    private var followed: Set<String> = emptySet()

    @Volatile
    private var ownName: String = ""

    /** Bumped when facts arrive or the filter changes, so feeds look again. */
    var revision by mutableIntStateOf(0)
        private set

    val active: Boolean get() = filter.enabled

    val activeInComments: Boolean get() = filter.enabled && filter.inComments

    fun configure(filter: AccountFilter, joined: Set<String>, followed: Set<String>, ownName: String?) {
        val lowerJoined = joined.mapTo(HashSet()) { communityKey(it) }
        val lowerFollowed = followed.mapTo(HashSet()) { userKey(it) }
        val own = userKey(ownName.orEmpty())
        if (filter == this.filter && lowerJoined == this.joined && lowerFollowed == this.followed && own == this.ownName) return
        this.filter = filter
        this.joined = lowerJoined
        this.followed = lowerFollowed
        this.ownName = own
        revision += 1
    }

    fun factsFor(author: String): AuthorFacts? {
        val key = userKey(author)
        synchronized(lock) {
            val (found, at) = facts[key] ?: return null
            if (nowMs() - at > TTL_MS) {
                facts.remove(key)
                return null
            }
            return found
        }
    }

    /**
     * FEEDFILTER01_NEVER_HIDES_WHAT_THE_READER_CHOSE_V1: never the reader's own posts, a
     * joined community, a followed person, a moderator or an admin.
     */
    fun hides(post: Post): Boolean {
        val current = filter
        if (!current.enabled || post.moderatorPost) return false
        return hidesAuthorIn(current, post.author, post.community)
    }

    /**
     * FEEDFILTER03_COMMENTS_OUTSIDE_THE_LIMITS_ARE_FOLDED_V1: the same limits for a comment in
     * a thread of [community]; never the post's author or a moderator, and not the
     * no-visible-comments check (one request per author is too many for a thread).
     */
    fun hidesComment(comment: Comment, community: String, parentAuthor: String? = null): Boolean {
        val current = filter
        if (!current.enabled || !current.inComments || comment.isOp || comment.isModerator) return false
        // FEEDFILTER04_A_REPLY_TO_THE_READER_IS_NEVER_FOLDED_V1
        if (parentAuthor != null && ownName.isNotEmpty() && userKey(parentAuthor) == ownName) return false
        return hidesAuthorIn(current.copy(noVisibleComments = false), comment.author, community)
    }

    private fun hidesAuthorIn(current: AccountFilter, name: String, community: String): Boolean {
        val author = userKey(name)
        if (author.isEmpty() || author == "[deleted]" || author == ownName || author in followed) return false
        if (communityKey(community) in joined) return false
        if (author in admins) return false
        val found = factsFor(author) ?: return false
        if (found.admin) return false
        return current.hidesAuthor(found, nowMs() / 1_000L)
    }

    internal fun record(author: String, found: AuthorFacts) {
        val key = userKey(author)
        if (key.isEmpty()) return
        synchronized(lock) {
            facts[key] = found to nowMs()
            while (facts.size > MAX_AUTHORS) facts.remove(facts.keys.first())
        }
        scheduleSave()
    }

    /** Tests: facts recorded by hand arrive the way a lookup's do. */
    internal fun factsArrivedForTest() {
        revision += 1
    }

    internal fun clearForTest() {
        synchronized(lock) { facts.clear() }
        admins.clear()
        synchronized(seenPosts) { seenPosts.clear() }
        synchronized(visitDecisions) { visitDecisions.clear() }
        store = null
        storeExecutor = null
        installStarted.set(false)
        saveScheduled.set(false)
        lastFailureReportedAtMs = Long.MIN_VALUE / 2
        filter = AccountFilter()
        joined = emptySet()
        followed = emptySet()
        ownName = ""
    }

    /**
     * FEEDFILTER03: reads what is missing about a comment page's authors (username -> "t2_…")
     * before the page is shown, so no comment folds while it is read.
     */
    internal suspend fun resolveCommentAuthors(http: SubshellHttpClient, fullnamesByAuthor: Map<String, String>) {
        if (!activeInComments || fullnamesByAuthor.isEmpty()) return
        val unknown = fullnamesByAuthor.entries
            .filter { (name, _) -> userKey(name) != "[deleted]" && factsFor(name) == null }
            .mapNotNull { (name, fullname) -> fullname.redditAccountFullnameOrNull()?.let { id -> id to name } }
            .toMap()
        if (unknown.isEmpty()) return
        val result = withTimeoutOrNull(COMMENT_LOOKUP_TIMEOUT_MS) { accountDataByIds(http, unknown.keys) }
        if (result !is NetworkResult.Success) {
            reportFailure("comments", result, unknown.size)
            return
        }
        var changed = false
        result.value.forEach { (id, data) ->
            val name = unknown[id] ?: return@forEach
            val commentKarma = data.commentKarma ?: return@forEach
            record(
                name,
                AuthorFacts(
                    commentKarma = commentKarma,
                    postKarma = data.linkKarma ?: 0L,
                    createdEpochSeconds = data.createdUtc?.toLong() ?: 0L,
                ),
            )
            changed = true
        }
        if (changed) revision += 1
    }

    /** Reads what is missing about [authors] (one page); see the class comment. */
    internal suspend fun resolve(http: SubshellHttpClient, authors: List<ListingAuthor>) {
        val current = filter
        if (!current.enabled || authors.isEmpty()) return
        var changed = false
        // FEEDFILTERREVIEW01_AN_ADMIN_IS_NEVER_HIDDEN_WHATEVER_IS_KNOWN_V1: facts read in a thread or
        // kept from an earlier day say admin=false; the listing's own mark always counts.
        authors.filter { it.distinguished == "admin" }.forEach { noteAdmin(it.name) }
        val unknown = authors
            .filter { it.fullname != null && userKey(it.name) != "[deleted]" && factsFor(it.name) == null }
            .distinctBy { it.fullname }
        if (unknown.isNotEmpty()) {
            val admins = authors.filter { it.distinguished == "admin" }.mapTo(HashSet()) { userKey(it.name) }
            val byId = unknown.associateBy { it.fullname!! }
            val result = withTimeoutOrNull(LOOKUP_TIMEOUT_MS) { accountDataByIds(http, byId.keys) }
            if (result !is NetworkResult.Success) reportFailure("feed", result, byId.size)
            if (result is NetworkResult.Success) {
                result.value.forEach { (id, data) ->
                    val author = byId[id] ?: return@forEach
                    val commentKarma = data.commentKarma ?: return@forEach
                    record(
                        author.name,
                        AuthorFacts(
                            commentKarma = commentKarma,
                            postKarma = data.linkKarma ?: 0L,
                            createdEpochSeconds = data.createdUtc?.toLong() ?: 0L,
                            admin = userKey(author.name) in admins,
                        ),
                    )
                    changed = true
                }
            }
        }
        if (current.noVisibleComments && !budgetLow()) {
            val withoutLimit = current.copy(noVisibleComments = false)
            val nowSeconds = nowMs() / 1_000L
            val toCheck = authors.map { it.name }.distinctBy(::userKey).mapNotNull { name ->
                val known = factsFor(name) ?: return@mapNotNull null
                // Only when the answer can change what is shown.
                // FEEDFILTERREVIEW01_NO_KARMA_IS_CHECKED_TOO_V1: 0 or less was skipped, the most throwaway-looking.
                if (known.noVisibleComments != null || known.admin) return@mapNotNull null
                // FEEDFILTER02: above the limit the answer hides nothing, so it is not asked.
                if (known.commentKarma >= AccountFilter.NO_VISIBLE_COMMENTS_KARMA_LIMIT) return@mapNotNull null
                if (withoutLimit.hidesAuthor(known, nowSeconds)) return@mapNotNull null
                name to known
            }
            if (toCheck.isNotEmpty()) {
                val permits = Semaphore(COMMENTS_PARALLEL)
                withTimeoutOrNull(COMMENTS_TIMEOUT_MS) {
                    coroutineScope {
                        toCheck.map { (name, known) ->
                            async {
                                permits.withPermit {
                                    val visible = hasVisibleComment(http, name) ?: return@withPermit
                                    record(name, known.copy(noVisibleComments = !visible))
                                }
                            }
                        }.awaitAll()
                    }
                }
                changed = true
            }
        }
        if (changed) revision += 1
    }

    /**
     * FEEDFILTER01_NO_VISIBLE_COMMENTS_IS_WHAT_IS_CHECKED_V1: Reddit's empty listing has no flag
     * (measured 2026-12-06); a hidden profile and an author who deleted every comment look
     * the same, so the setting names what is checked. Null when the read failed.
     */
    private suspend fun hasVisibleComment(http: SubshellHttpClient, name: String): Boolean? {
        val result = http.getJson(
            request = JsonGetRequest(
                pathSegments = listOf("user", name, "comments"),
                queryParameters = listOf("raw_json" to "1", "limit" to "1"),
            ),
            deserializer = RedditReadListingDto.serializer(),
        )
        return (result as? NetworkResult.Success)?.value?.data?.children?.isNotEmpty()
    }

    private fun budgetLow(): Boolean {
        val snapshot = RedditReadDiagnostics.rateLimitSnapshot() ?: return false
        val resetAt = snapshot.atEpochMs + (snapshot.resetSeconds ?: 0) * 1_000L
        return snapshot.remaining < COMMENTS_MIN_REMAINING && nowMs() < resetAt
    }

    private fun userKey(name: String): String = name.trim().removePrefix("u/").lowercase(Locale.ROOT)

    private fun communityKey(name: String): String = name.trim().removePrefix("r/").lowercase(Locale.ROOT)
}
