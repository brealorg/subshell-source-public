package io.github.brealorg.subshell.data.cache

import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.RepositoryLoadOperation
import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.RepositoryQueryKey
import io.github.brealorg.subshell.data.RepositoryResult
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.isAuthenticatedAccountScoped
import io.github.brealorg.subshell.data.scopedToAccount
import io.github.brealorg.subshell.data.network.NetworkPage
import io.github.brealorg.subshell.BuildConfig
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.Community
import io.github.brealorg.subshell.model.CommunityDiscoveryItem
import io.github.brealorg.subshell.model.InboxItem
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.ProfileCommentFixture
import io.github.brealorg.subshell.model.UserFixture
import java.io.Closeable
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

internal fun interface CacheClock {
    fun nowEpochMs(): Long
}

internal object SystemCacheClock : CacheClock {
    override fun nowEpochMs(): Long = System.currentTimeMillis()
}

internal class MutableCacheClock(
    var epochMs: Long,
) : CacheClock {
    override fun nowEpochMs(): Long = epochMs
}

internal data class CachedPostPage(
    val posts: List<Post>,
    val nextCursor: String?,
    val generation: Int,
    val stale: Boolean,
    val lastSuccessfulRefreshEpochMs: Long,
)

internal data class CachedPostFeedSnapshot(
    val posts: List<Post>,
    val remoteNextCursor: String?,
    val generation: Int,
    val terminal: Boolean,
    val stale: Boolean,
    val lastSuccessfulRefreshEpochMs: Long,
)

/** CACHE01_WRITE_RETURNS_STORED_METADATA_V1: the stored query after a page write. */
internal data class CachedPostPageWrite(
    val storedItemCount: Int,
    val generation: Int,
    val remoteNextCursor: String?,
    val terminal: Boolean,
)

/** OFFLINENIGHT01: an offline copy and when it was last saved. */
internal data class CachedOfflineCopy(val posts: List<Post>, val savedAtEpochMs: Long)

internal data class CachedSubscriptionSnapshot(
    val communities: List<Community>,
    val lastSuccessfulRefreshEpochMs: Long,
)

internal data class CachedCommunityDiscoverySnapshot(
    val items: List<CommunityDiscoveryItem>,
    val lastSuccessfulRefreshEpochMs: Long,
)

internal data class CachedLiveInboxSnapshot(
    val items: List<InboxItem>,
    val nextCursor: String?,
    val locallySeenIds: Set<String>,
    val lastSuccessfulRefreshEpochMs: Long,
)

internal fun interface CacheWriteTransactionObserver {
    fun beforeCommit(queryKey: RepositoryQueryKey)
}

private object NoOpCacheWriteTransactionObserver : CacheWriteTransactionObserver {
    override fun beforeCommit(queryKey: RepositoryQueryKey) = Unit
}

internal data class SubshellCacheDiagnostics(
    val queryCount: Int,
    val queryEntryCount: Int,
    val postCount: Int,
    val localMutationCount: Int,
)

internal data class SubshellCacheQueryMetadata(
    val generation: Int,
    val nextCursor: String?,
    val terminal: Boolean,
    val lastSuccessfulRefreshEpochMs: Long,
)

internal data class RestoredLocalMutation(
    val mutationKey: String,
    val kind: String,
    val subjectId: String,
    val payload: String,
    val updatedAtEpochMs: Long,
)

/** Deletes what the offline cache holds for one signed-in account (MED4A). */
internal fun interface AccountCacheRemover {
    fun removeAccount(accountStableId: String)
}

/**
 * OCB102_DELETED_POST_LEAVES_THE_CACHE_V1: a post Reddit confirmed deleted was
 * hidden only in memory; after a restart the cached feed and history pages
 * showed it again until a refresh replaced them.
 */
internal fun interface DeletedPostCacheRemover {
    fun removeDeletedPost(postId: String)
}

internal class RoomSubshellCacheStore(
    private val database: SubshellCacheDatabase,
    private val clock: CacheClock = SystemCacheClock,
    private val maxQueryCount: Int = DEFAULT_MAX_QUERY_COUNT,
    private val freshForMs: Long = DEFAULT_FRESH_FOR_MS,
    private val ownsDatabase: Boolean = true,
    private val maxCommentThreads: Int = DEFAULT_MAX_COMMENT_THREADS,
    private val maxProfileCommentLists: Int = DEFAULT_MAX_PROFILE_COMMENT_LISTS,
    private val transactionObserver: CacheWriteTransactionObserver =
        NoOpCacheWriteTransactionObserver,
    // PRIVATECACHE04: a single seal call that takes longer than this ends the sweep for this process.
    private val stuckSealOpMs: Long = DEFAULT_STUCK_SEAL_OP_MS,
    // PRIVATECACHE05: how long after the store opens the sweep waits before its first step, and the
    // pause between steps; a step is also skipped while other cache calls are queued.
    private val legacySweepDelayMs: Long = DEFAULT_LEGACY_SWEEP_DELAY_MS,
    private val legacySweepGapMs: Long = DEFAULT_LEGACY_SWEEP_GAP_MS,
) : Closeable, AccountCacheRemover, DeletedPostCacheRemover {
    private val dao = database.cacheDao()
    private val executor = java.util.concurrent.ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        java.util.concurrent.LinkedBlockingQueue(),
    ) { runnable ->
        Thread(runnable, "subshell-data03-room").apply {
            isDaemon = true
        }
    }

    // PRIVATECACHE05_THE_SWEEP_WAITS_FOR_AN_IDLE_CACHE_V1: a thread that only counts down to the next
    // sweep step; the step itself runs on the cache thread.
    private val sweepTimer = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "subshell-data03-sweep").apply {
            isDaemon = true
        }
    }

    init {
        require(maxQueryCount > 0) { "Max query count must be positive" }
        require(freshForMs >= 0L) { "Cache freshness window cannot be negative" }
    }

    @Volatile
    private var legacySweepStopped = false

    // PRIVATECACHE04_LEGACY_ROWS_ARE_SEALED_IN_SMALL_STEPS_V1: one step is one task on the cache
    // thread, so a read queued meanwhile waits for at most one step, not for every row. The next step
    // is queued only after this one is done and only while the last one made progress.
    // Only touched on the cache thread: the totals of the sweep for the timing line.
    private var sweepStartedNanos = 0L
    private var sweepRows = 0
    private var sweepSteps = 0

    // PRIVATECACHE01 / PRIVATECACHE04 / PRIVATECACHE05: seal what an older build left in plain text, a few
    // rows at a time and only while the cache is idle (every Keystore call can be slow on some phones,
    // and the first start after an update has the most rows to do). Declared last, so the fields the
    // first step uses exist before a timer can fire.
    init {
        if (database.payloadSeal.encrypts) {
            scheduleLegacySweepStep(legacySweepDelayMs)
        }
    }

    // PRIVATECACHE05_THE_SWEEP_WAITS_FOR_AN_IDLE_CACHE_V1 (#296): measured on a phone over real data, a
    // sweep that starts at once and runs in steps still took the cache thread from the feed's many
    // small cache calls (the feed showed posts four seconds later with a normal Keystore, and
    // forty-eight seconds later with one that takes 100 ms per call). So the first step waits
    // [legacySweepDelayMs], and a step runs only when no other cache call is queued; otherwise it
    // tries again a little later. The plain rows stay readable meanwhile.
    private fun scheduleLegacySweepStep(afterMs: Long) {
        try {
            sweepTimer.schedule(
                {
                    try {
                        executor.execute { runLegacySweepStep() }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        // The store was closed: the next process picks the rest up.
                    }
                },
                afterMs,
                TimeUnit.MILLISECONDS,
            )
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The store was closed.
        }
    }

    private fun runLegacySweepStep() {
        if (legacySweepStopped) return
        if (executor.queue.isNotEmpty()) {
            scheduleLegacySweepStep(SWEEP_BUSY_RETRY_MS)
            return
        }
        if (sweepSteps == 0) sweepStartedNanos = System.nanoTime()
        var failed = false
        val sealed = try {
            sealLegacyStep(SWEEP_STEP_ROWS, SWEEP_STEP_BUDGET_MS)
        } catch (_: RuntimeException) {
            failed = true
            0
        }
        sweepRows += sealed
        sweepSteps += 1
        if (sealed == 0 && !failed && !legacySweepStopped) recordSweepFinishedIfNothingIsLeft()
        if (sealed > 0 && !legacySweepStopped) {
            scheduleLegacySweepStep(legacySweepGapMs)
        } else if (BuildConfig.DEBUG && (sweepRows > 0 || legacySweepStopped)) {
            android.util.Log.i(
                "SubshellStartup",
                "cache sweep: $sweepRows rows sealed in $sweepSteps steps, " +
                    "${(System.nanoTime() - sweepStartedNanos) / 1_000_000} ms" +
                    if (legacySweepStopped) " (stopped: a seal call was too slow)" else "",
            )
        }
    }

    // CACHE01_READ_TOUCHES_ONLY_LAST_ACCESS_V1: metadata, count and rows are
    // read in one transaction, so another connection's write cannot land in
    // between, and only last access is written back.
    fun readPostPage(request: RepositoryPageRequest): CachedPostPage? = databaseCall {
        database.runInTransaction<CachedPostPage?> { readPostPageLocked(request) }
    }

    private fun readPostPageLocked(request: RepositoryPageRequest): CachedPostPage? {
        val query = dao.queryMetadata(request.queryKey.value) ?: return null
        readInThisProcess += request.queryKey.value
        val offset = when (val cursor = request.cursor) {
            null -> 0
            else -> cursor.toIntOrNull()?.coerceAtLeast(0)
                ?: return null
        }
        val totalEntries = dao.queryEntryCount(request.queryKey.value)
        if (offset > totalEntries) return null

        val entities = dao.queryPosts(
            queryKey = request.queryKey.value,
            offset = offset,
            limit = request.limit,
        )
        if (entities.isEmpty() && offset == totalEntries && query.nextCursor == request.cursor) {
            return null
        }
        if (entities.isEmpty() && totalEntries > 0 && offset < totalEntries) {
            return null
        }

        val posts = entities.decodedPostsOrNull() ?: return null
        val now = clock.nowEpochMs()
        dao.touchQuery(request.queryKey.value, now)
        val consumed = entities.size
        val resolvedNextCursor = when {
            offset + consumed < totalEntries -> (offset + consumed).toString()
            else -> query.nextCursor
        }
        return CachedPostPage(
            posts = posts,
            nextCursor = resolvedNextCursor,
            generation = query.generation,
            stale = now - query.lastSuccessfulRefreshEpochMs > freshForMs,
            lastSuccessfulRefreshEpochMs = query.lastSuccessfulRefreshEpochMs,
        )
    }

    // CACHE01_READ_TOUCHES_ONLY_LAST_ACCESS_V1
    fun readPostFeedSnapshot(
        queryKey: RepositoryQueryKey,
    ): CachedPostFeedSnapshot? = databaseCall {
        database.runInTransaction<CachedPostFeedSnapshot?> { readPostFeedSnapshotLocked(queryKey) }
    }

    private fun readPostFeedSnapshotLocked(
        queryKey: RepositoryQueryKey,
    ): CachedPostFeedSnapshot? {
        val query = dao.queryMetadata(queryKey.value) ?: return null
        readInThisProcess += queryKey.value
        val totalEntries = dao.queryEntryCount(queryKey.value)
        val entities = dao.queryPosts(
            queryKey = queryKey.value,
            offset = 0,
            limit = totalEntries,
        )
        if (entities.size != totalEntries) return null
        val posts = entities.decodedPostsOrNull() ?: return null

        val now = clock.nowEpochMs()
        dao.touchQuery(queryKey.value, now)
        return CachedPostFeedSnapshot(
            posts = posts,
            remoteNextCursor = query.nextCursor,
            generation = query.generation,
            terminal = query.terminal,
            stale = now - query.lastSuccessfulRefreshEpochMs > freshForMs,
            lastSuccessfulRefreshEpochMs = query.lastSuccessfulRefreshEpochMs,
        )
    }

    /**
     * ISSUE267_WIDGETS_SHOW_WHAT_THE_APP_HAS_STORED_V1: the stored feed whose
     * query key starts with [prefix] and was refreshed last, or null.
     */
    fun newestPostFeedSnapshot(prefix: String): CachedPostFeedSnapshot? = databaseCall {
        database.runInTransaction<CachedPostFeedSnapshot?> {
            val escaped = prefix
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")
            dao.newestQueryKeyWithPrefix(escaped)
                ?.let { key -> readPostFeedSnapshotLocked(RepositoryQueryKey(key)) }
        }
    }

    fun copyPostFeedIfAbsent(
        sourceQueryKey: RepositoryQueryKey,
        destinationQueryKey: RepositoryQueryKey,
    ): Boolean = databaseCall {
        database.runInTransaction<Boolean> {
            if (dao.queryMetadata(destinationQueryKey.value) != null) {
                return@runInTransaction false
            }
            val source = dao.queryMetadata(sourceQueryKey.value)
                ?: return@runInTransaction false
            val totalEntries = dao.queryEntryCount(sourceQueryKey.value)
            val sourcePosts = dao.queryPosts(
                queryKey = sourceQueryKey.value,
                offset = 0,
                limit = totalEntries,
            )
            if (sourcePosts.size != totalEntries) {
                return@runInTransaction false
            }
            val now = clock.nowEpochMs()
            dao.upsertQuery(
                source.copy(
                    queryKey = destinationQueryKey.value,
                    lastAccessEpochMs = now,
                ),
            )
            dao.insertQueryEntries(
                sourcePosts.mapIndexed { index, post ->
                    CachedQueryEntryEntity(
                        queryKey = destinationQueryKey.value,
                        postId = post.postId,
                        position = index,
                        generation = source.generation,
                    )
                },
            )
            transactionObserver.beforeCommit(destinationQueryKey)
            evictLeastRecentlyUsedQueriesLocked()
            true
        }
    }

    // CACHE01_WRITE_RETURNS_STORED_METADATA_V1: the result is read in the
    // write transaction (no second read and decode of the whole feed). An
    // APPEND whose cursor is no longer the stored one writes nothing and
    // returns null: the listing was replaced while the page was fetched.
    fun writeNetworkPostPage(
        request: RepositoryPageRequest,
        page: NetworkPage<Post>,
        receivedAtEpochMs: Long,
    ): CachedPostPageWrite? {
        require(receivedAtEpochMs >= 0L) {
            "Network receipt timestamp cannot be negative"
        }
        return writePostPage(
            request = request,
            posts = page.items,
            nextCursor = page.nextCursor,
            successfulRefreshEpochMs = receivedAtEpochMs,
            requireStoredAppendCursor = true,
        )
    }

    /**
     * LINKEDPOST01_A_POST_OPENED_FROM_A_LINK_IS_STORED_V1: a post opened from a
     * link, notification, Inbox item, search hit or queue item came from Reddit
     * and lived only in memory, so after process death the restore found no
     * stored post and dropped the screen. It is stored as a one-post list of its
     * account: the orphan clean-up keeps a row a list points at, the query cap
     * bounds how many there are, and the row is the account's scoped (sealed) row.
     */
    fun storeLinkedPost(accountStableId: String, post: Post) {
        if (accountStableId.isBlank() || post.id.isBlank()) return
        writePostPage(
            request = RepositoryPageRequest(
                limit = 1,
                queryKey = linkedPostQueryKey(accountStableId, post.id),
                operation = RepositoryLoadOperation.REFRESH,
            ),
            posts = listOf(post),
            nextCursor = null,
            successfulRefreshEpochMs = clock.nowEpochMs(),
        )
    }

    fun writePostResult(
        request: RepositoryPageRequest,
        result: RepositoryResult<List<Post>>,
    ) {
        when (result) {
            is RepositoryResult.Content -> writePostPage(
                request = request,
                posts = result.value,
                nextCursor = result.nextCursor,
                successfulRefreshEpochMs = clock.nowEpochMs(),
            )
            is RepositoryResult.Empty -> writeEmptyPostPage(
                request = request,
                successfulRefreshEpochMs = clock.nowEpochMs(),
            )
            RepositoryResult.Loading,
            is RepositoryResult.Offline,
            is RepositoryResult.Error,
            -> Unit
        }
    }

    // ISSUE70_POST_LOOKUP_STAYS_IN_ITS_ACCOUNT_V1: the account's own scoped row
    // (an exact key read), else the unscoped row; never another account's.
    fun postForAccount(postId: String, accountStableId: String?): Post? = databaseCall {
        val accountRow = accountStableId
            ?.takeIf(String::isNotBlank)
            ?.let { account -> dao.post(accountScopedPostRowKey(account, postId)) }
        (accountRow ?: dao.post(postId))
            ?.let(::decodePostOrNull)
    }

    /**
     * VOTESSOT01_SETTLED_ACTIONS_REACH_THE_STORE_V1: rewrites the account's
     * scoped row and the unscoped row of one post (either id spelling) with
     * [transform], on the store's thread without waiting (callers are on Main).
     * A row that is missing, unreadable or unchanged is left.
     */
    fun updateStoredPostLater(
        accountStableId: String,
        postFullname: String,
        transform: (Post) -> Post,
    ) {
        val bare = postFullname.trim().removePrefix("t3_").takeIf(String::isNotEmpty) ?: return
        val now = clock.nowEpochMs()
        executor.execute {
            bestEffort {
                database.runInTransaction {
                    val keys = listOf("t3_$bare", bare).flatMap { postId ->
                        listOf(accountScopedPostRowKey(accountStableId, postId), postId)
                    }
                    keys.distinct().forEach { key ->
                        val entity = dao.post(key) ?: return@forEach
                        val stored = decodePostOrNull(entity) ?: return@forEach
                        val updated = transform(stored)
                        if (updated != stored) {
                            dao.upsertPosts(
                                listOf(entity.copy(payload = encodePostPayload(entity.postId, updated), lastAccessEpochMs = now)),
                            )
                        }
                    }
                }
            }
        }
    }

    // CACHE05_ACCOUNT_SCOPED_POST_ROWS_V1: an unscoped row first, else the
    // most recently used account-scoped row of that post.
    fun post(postId: String): Post? = databaseCall {
        (dao.post(postId) ?: dao.scopedPost("$CACHED_POST_ROW_SEPARATOR$postId"))
            ?.let(::decodePostOrNull)
    }

    // CACHE02_UNREADABLE_POST_IS_A_CACHE_MISS_V1: a payload this build cannot
    // read (a newer build's field count after installing an older one over
    // it, or a damaged row) makes the read a cache miss instead of throwing
    // out of every feed read; the next network write replaces the rows.
    private fun List<CachedPostEntity>.decodedPostsOrNull(): List<Post>? =
        map { entity -> decodePostOrNull(entity) ?: return null }

    // PRIVATECACHE03_ACCOUNT_SCOPED_POST_ROWS_ARE_SEALED_V1: a row of an account-scoped feed (Home,
    // Saved, Upvoted ...) carries that account's vote and saved state, so it is stored sealed; a
    // row of a public feed stays as it is. Reading opens either: a plain payload passes through.
    // SECHARDEN06_A_PLAIN_ROW_IS_REFUSED_AFTER_THE_SWEEP_V1: a row of an account-scoped feed opens
    // through the sealed-place check; a public row (no account in its key) stays plain on purpose.
    private fun decodePostOrNull(entity: CachedPostEntity): Post? =
        decodeOrNull {
            val payload = if (entity.postId.contains(CACHED_POST_ROW_SEPARATOR)) {
                openAccountPlace(entity.payload, CachePayloadSeal.PLACE_POST_SCOPED, postRowAccount(entity.postId))
            } else {
                database.payloadSeal.open(entity.payload, CachePayloadSeal.PLACE_POST_SCOPED)
            }
            SubshellCacheCodec.decodePost(payload)
        }

    private fun encodePostPayload(rowKey: String, post: Post): String {
        val plain = SubshellCacheCodec.encodePost(post)
        return if (rowKey.contains(CACHED_POST_ROW_SEPARATOR)) {
            database.payloadSeal.sealForAccount(plain, CachePayloadSeal.PLACE_POST_SCOPED, postRowAccount(rowKey))
        } else {
            plain
        }
    }

    // PRIVATECACHE01_PRIVATE_ROWS_ARE_SEALED_V1: inbox items and the joined-community list
    // are the reader's own; they are stored through the database's seal (CachePayloadSeal).
    private fun encodeInboxPayload(item: InboxItem): String =
        database.payloadSeal.seal(SubshellCacheCodec.encodeInboxItem(item), CachePayloadSeal.PLACE_INBOX)

    private fun decodeInboxPayload(payload: String): InboxItem =
        SubshellCacheCodec.decodeInboxItem(openSealedPlace(payload, CachePayloadSeal.PLACE_INBOX))

    // SECHARDEN09_A_ROW_IS_BOUND_TO_ITS_ACCOUNT_V1: a live inbox row, a joined community and an
    // account-scoped post row are sealed with their account bound in (e3), so a row moved into
    // another account's place fails its tag. The older cached_inbox table has no account column
    // and stays e2.
    private fun encodeLiveInboxPayload(account: String, item: InboxItem): String =
        database.payloadSeal.sealForAccount(SubshellCacheCodec.encodeInboxItem(item), CachePayloadSeal.PLACE_INBOX, account)

    private fun decodeLiveInboxPayload(entity: CachedLiveInboxEntryEntity): InboxItem =
        SubshellCacheCodec.decodeInboxItem(
            openAccountPlace(entity.payload, CachePayloadSeal.PLACE_INBOX, entity.accountStableId),
        )

    private fun encodeSubscriptionPayload(account: String, community: Community): String =
        database.payloadSeal.sealForAccount(
            SubshellCacheCodec.encodeCommunity(community),
            CachePayloadSeal.PLACE_SUBSCRIPTION,
            account,
        )

    private fun decodeSubscriptionPayload(entity: CachedSubscriptionEntity): Community =
        SubshellCacheCodec.decodeCommunity(
            openAccountPlace(entity.payload, CachePayloadSeal.PLACE_SUBSCRIPTION, entity.accountStableId),
        )

    /**
     * PRIVATECACHE01: rows an older build wrote in plain text are sealed once, when the store
     * starts. A row that cannot be read as it is stays as it is (it is a cache miss and the next
     * network write replaces it); nothing is ever sealed from a guess.
     */
    /** Seals every plain row now (tests, and callers that want it done in one go). */
    fun sealLegacyPayloads(): Int = databaseCall {
        var total = 0
        while (true) {
            val sealed = sealLegacyStep(Int.MAX_VALUE, Long.MAX_VALUE)
            if (sealed == 0) break
            total += sealed
        }
        if (!legacySweepStopped) recordSweepFinishedIfNothingIsLeft()
        total
    }

    /**
     * SECHARDEN06_A_PLAIN_ROW_IS_REFUSED_AFTER_THE_SWEEP_V1: a value without a sealed prefix in a
     * sealed place (inbox, live inbox, joined communities, account-scoped posts) was read as plain
     * text, so older builds' rows could be sealed; it also let a plain row written into the
     * database stand in for a sealed one. Once the sweep has sealed every such row of this database
     * (the marker [SubshellCacheDatabase.sealedRowsMarker] says so) no legitimate plain row can
     * remain (every write since seals or writes "could not seal"), so a plain value there is
     * refused: definitely unreadable, a cache miss (CACHE06), and the sweep marks it e0. Before the
     * marker nothing changes.
     */
    private fun openSealedPlace(payload: String, place: String): String {
        if (!CachePayloadSeal.isSealed(payload) && plainRowsAreRefused()) {
            throw IllegalArgumentException("A plain value in a sealed cache place is refused")
        }
        return database.payloadSeal.open(payload, place)
    }

    /**
     * SECHARDEN09_AN_UNBOUND_ROW_IS_REFUSED_AFTER_THE_SWEEP_V1: a row of a table whose account is
     * known (live inbox, joined communities, account-scoped posts) opens with that account. An
     * older row (e2, e1, plain) has no account bound in and is read as before until the sweep has
     * moved every such row to e3 ([SubshellCacheDatabase.accountBoundRowsMarker]); after that an
     * older row there is refused (a cache miss), so a row cannot be moved into another account's
     * place by writing an older kind of value. Before the marker nothing changes.
     */
    private fun openAccountPlace(payload: String, place: String, account: String): String {
        if (!CachePayloadSeal.isSealed(payload) && plainRowsAreRefused()) {
            throw IllegalArgumentException("A plain value in a sealed cache place is refused")
        }
        if (!payload.startsWith(CachePayloadSeal.ACCOUNT_BOUND_PREFIX) && accountRowsAreBound()) {
            throw IllegalArgumentException("A row without its account bound in is refused")
        }
        return database.payloadSeal.openForAccount(payload, place, account)
    }

    @Volatile
    private var accountRowsBound = false

    private fun accountRowsAreBound(): Boolean {
        if (accountRowsBound) return true
        if (!database.payloadSeal.bindsAccounts) return false
        val marker = database.accountBoundRowsMarker ?: return false
        val exists = try {
            marker.isFile
        } catch (_: SecurityException) {
            false
        }
        if (exists) accountRowsBound = true
        return exists
    }

    @Volatile
    private var plainRowsRefused = false

    private fun plainRowsAreRefused(): Boolean {
        if (plainRowsRefused) return true
        if (!database.payloadSeal.encrypts) return false
        val marker = database.sealedRowsMarker ?: return false
        val exists = try {
            marker.isFile
        } catch (_: SecurityException) {
            false
        }
        if (exists) plainRowsRefused = true
        return exists
    }

    /**
     * SECHARDEN06: the sweep is done when, with an encrypting seal, no row of a sealed place is
     * left without the current prefix (checked again here, not inferred from a step that sealed
     * nothing: a row the seal could not seal just now is still plain). Then the marker is written.
     * SECHARDEN09: the three tables whose account is known count as done only when every row is
     * account-bound (their own current prefix, e3); when they are, and the seal binds accounts,
     * the account marker is written too. Each marker is written at most once.
     */
    private fun recordSweepFinishedIfNothingIsLeft() {
        val plainMarker = database.sealedRowsMarker?.takeUnless { plainRowsRefused }
        val accountMarker = database.accountBoundRowsMarker?.takeUnless { accountRowsBound }
        if (plainMarker == null && accountMarker == null) return
        bestEffort {
            databaseCall {
                val seal = database.payloadSeal
                if (!seal.encrypts) return@databaseCall
                val accountPrefix = seal.accountBoundPrefix
                val accountTablesDone = dao.unsealedLiveInboxEntries(accountPrefix, 1).isEmpty() &&
                    dao.unsealedSubscriptions(accountPrefix, 1).isEmpty() &&
                    dao.unsealedScopedPosts(accountPrefix, 1).isEmpty()
                if (!accountTablesDone || legacySweepStopped) return@databaseCall
                if (plainMarker != null && dao.unsealedInbox(seal.currentPrefix, 1).isEmpty()) {
                    plainMarker.parentFile?.mkdirs()
                    if (!plainMarker.isFile) plainMarker.writeText("sealed\n")
                    plainRowsRefused = true
                }
                if (accountMarker != null && seal.bindsAccounts) {
                    accountMarker.parentFile?.mkdirs()
                    if (!accountMarker.isFile) accountMarker.writeText("bound\n")
                    accountRowsBound = true
                }
            }
        }
    }

    /**
     * One bounded piece of the sweep: at most [maxRows] rows and, after the first, no new row once
     * [budgetMs] has passed. Returns how many rows it sealed (0 = nothing more to do or nothing
     * that could be sealed). Runs in one transaction on the cache thread.
     */
    private fun sealLegacyStep(maxRows: Int, budgetMs: Long): Int = databaseCall {
        val seal = database.payloadSeal
        if (!seal.encrypts) return@databaseCall 0
        val started = System.nanoTime()
        val budgetNanos = if (budgetMs == Long.MAX_VALUE) Long.MAX_VALUE else budgetMs * 1_000_000L
        var left = maxRows
        database.runInTransaction<Int> {
            var total = 0
            fun <R> table(
                fetch: (Int) -> List<R>,
                open: (R) -> String,
                reseal: (R, String) -> String,
                withPayload: (R, String) -> R,
                write: (List<R>) -> Unit,
            ) {
                if (left <= 0 || legacySweepStopped) return
                if (total > 0 && System.nanoTime() - started >= budgetNanos) return
                val sealed = sealRows(fetch(left), open, reseal, withPayload, write, started, budgetNanos, total > 0)
                total += sealed
                left -= sealed
            }
            // SECHARDEN09_A_ROW_IS_BOUND_TO_ITS_ACCOUNT_V1: each table has its own current prefix:
            // e3 where the account is known, e2 for cached_inbox; an e2 row of an account table is
            // due to be sealed again, with its account.
            val prefix = seal.currentPrefix
            val accountPrefix = seal.accountBoundPrefix
            table(
                { limit -> dao.unsealedInbox(prefix, limit) },
                { row -> openSealedPlace(row.payload, CachePayloadSeal.PLACE_INBOX) },
                { _, plain -> seal.seal(plain, CachePayloadSeal.PLACE_INBOX) },
                { row, payload -> row.copy(payload = payload) },
                dao::upsertInbox,
            )
            table(
                { limit -> dao.unsealedLiveInboxEntries(accountPrefix, limit) },
                { row -> openAccountPlace(row.payload, CachePayloadSeal.PLACE_INBOX, boundAccount(row.accountStableId)) },
                { row, plain -> seal.sealForAccount(plain, CachePayloadSeal.PLACE_INBOX, row.accountStableId) },
                { row, payload -> row.copy(payload = payload) },
                dao::upsertLiveInboxEntries,
            )
            table(
                { limit -> dao.unsealedSubscriptions(accountPrefix, limit) },
                { row -> openAccountPlace(row.payload, CachePayloadSeal.PLACE_SUBSCRIPTION, boundAccount(row.accountStableId)) },
                { row, plain -> seal.sealForAccount(plain, CachePayloadSeal.PLACE_SUBSCRIPTION, row.accountStableId) },
                { row, payload -> row.copy(payload = payload) },
                dao::upsertSubscriptions,
            )
            table(
                { limit -> dao.unsealedScopedPosts(accountPrefix, limit) },
                { row -> openAccountPlace(row.payload, CachePayloadSeal.PLACE_POST_SCOPED, boundAccount(postRowAccount(row.postId))) },
                { row, plain -> seal.sealForAccount(plain, CachePayloadSeal.PLACE_POST_SCOPED, postRowAccount(row.postId)) },
                { row, payload -> row.copy(payload = payload) },
                dao::upsertPosts,
            )
            total
        }
    }

    /**
     * Seals [rows] with the current seal. A row is plain text (rc.2) or an e1 value (1.0.0): it is
     * opened first (plain passes through; e1 costs a Keystore call) and sealed again. A row that is
     * definitely unreadable (the key is gone, or the value is damaged) is a cache miss anyway and is
     * marked "could not be sealed" so it leaves the sweep's selection; a failure that may only be a bad
     * moment of the Keystore marks nothing and ends the sweep for this process.
     */
    private fun <R> sealRows(
        rows: List<R>,
        open: (R) -> String,
        reseal: (R, String) -> String,
        withPayload: (R, String) -> R,
        write: (List<R>) -> Unit,
        stepStartedNanos: Long,
        budgetNanos: Long,
        alreadySealedInStep: Boolean,
    ): Int {
        val written = ArrayList<R>()
        for (row in rows) {
            if ((alreadySealedInStep || written.isNotEmpty()) && System.nanoTime() - stepStartedNanos >= budgetNanos) break
            val opStarted = System.nanoTime()
            val plain = try {
                open(row)
            } catch (error: RuntimeException) {
                if (error.isDefinitelyUnreadable()) {
                    written += withPayload(row, CachePayloadSeal.UNAVAILABLE_PREFIX)
                } else {
                    legacySweepStopped = true
                }
                if (legacySweepStopped) break
                continue
            }
            val stored = reseal(row, plain)
            if (System.nanoTime() - opStarted >= stuckSealOpMs * 1_000_000L) legacySweepStopped = true
            if (!stored.startsWith(CachePayloadSeal.UNAVAILABLE_PREFIX)) written += withPayload(row, stored)
            if (legacySweepStopped) break
        }
        if (written.isNotEmpty()) write(written)
        return written.size
    }

    // CACHE06_UNREADABLE_ROW_IS_A_CACHE_MISS_V1 (#204): the CACHE02 rule for
    // every cached type. A single row this build cannot read is a miss; a
    // list or snapshot with one is a miss as a whole (never shown with a
    // hole, never taken as the authoritative list).
    private inline fun <T> decodeOrNull(decode: () -> T): T? =
        try {
            decode()
        } catch (_: RuntimeException) {
            null
        }

    private inline fun <E, T> List<E>.decodedAllOrNull(decode: (E) -> T): List<T>? =
        map { entity -> decodeOrNull { decode(entity) } ?: return null }

    fun cacheCommunities(values: List<Community>) {
        if (values.isEmpty()) return
        val now = clock.nowEpochMs()
        databaseCall {
            dao.upsertCommunities(
                values.map { value ->
                    val normalizedValue = value.copy(
                        name = normalizeCachedCommunityName(value.name),
                    )
                    CachedCommunityEntity(
                        communityId = normalizedValue.id,
                        communityName = normalizedValue.name,
                        payload = SubshellCacheCodec.encodeCommunity(normalizedValue),
                        lastAccessEpochMs = now,
                    )
                },
            )
        }
    }

    fun communities(request: RepositoryPageRequest): List<Community> = databaseCall {
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        dao.communities(offset, request.limit)
            .decodedAllOrNull { entity -> SubshellCacheCodec.decodeCommunity(entity.payload) }
            .orEmpty()
    }

    fun community(name: String): Community? = databaseCall {
        val normalizedName = normalizeCachedCommunityName(name)
        val entity = dao.communityByName(normalizedName)
            ?: dao.communityByName("r/$normalizedName")
            ?: dao.communityByName("/r/$normalizedName")
        entity?.payload?.let { payload -> decodeOrNull { SubshellCacheCodec.decodeCommunity(payload) } }
    }

    fun replaceSubscriptionSnapshot(
        accountStableId: String,
        communities: List<Community>,
    ) {
        val normalizedAccountId = accountStableId.trim()
        require(normalizedAccountId.isNotEmpty()) {
            "Subscription account stable ID cannot be blank"
        }
        val normalizedCommunities = communities
            .map { community ->
                community.copy(name = normalizeCachedCommunityName(community.name))
            }
            .distinctBy { community -> community.id }
        val now = clock.nowEpochMs()
        databaseCall {
            database.runInTransaction {
                dao.deleteSubscriptions(normalizedAccountId)
                dao.upsertSubscriptionList(
                    CachedSubscriptionListEntity(
                        accountStableId = normalizedAccountId,
                        lastSuccessfulRefreshEpochMs = now,
                    ),
                )
                dao.upsertSubscriptions(
                    normalizedCommunities.mapIndexed { index, community ->
                        CachedSubscriptionEntity(
                            accountStableId = normalizedAccountId,
                            communityId = community.id,
                            position = index,
                            payload = encodeSubscriptionPayload(normalizedAccountId, community),
                        )
                    },
                )
            }
        }
    }

    fun subscriptionSnapshot(
        accountStableId: String,
    ): CachedSubscriptionSnapshot? = databaseCall {
        val normalizedAccountId = accountStableId.trim()
        require(normalizedAccountId.isNotEmpty()) {
            "Subscription account stable ID cannot be blank"
        }
        val metadata = dao.subscriptionList(normalizedAccountId)
            ?: return@databaseCall null
        CachedSubscriptionSnapshot(
            communities = dao.subscriptions(normalizedAccountId)
                .decodedAllOrNull { entity -> decodeSubscriptionPayload(entity) }
                ?: return@databaseCall null,
            lastSuccessfulRefreshEpochMs = metadata.lastSuccessfulRefreshEpochMs,
        )
    }

    fun replaceCommunityDiscoverySnapshot(
        cacheKey: String,
        items: List<CommunityDiscoveryItem>,
    ) {
        val normalizedCacheKey = cacheKey.trim()
        require(normalizedCacheKey.isNotEmpty()) {
            "Community discovery cache key cannot be blank"
        }
        val normalizedItems = items
            .map { item ->
                item.copy(
                    community = item.community.copy(
                        name = normalizeCachedCommunityName(item.community.name),
                    ),
                )
            }
            .distinctBy { item -> item.community.id }
        val now = clock.nowEpochMs()
        databaseCall {
            database.runInTransaction {
                dao.deleteCommunityDiscoveryEntries(normalizedCacheKey)
                dao.upsertCommunityDiscoveryList(
                    CachedCommunityDiscoveryListEntity(
                        cacheKey = normalizedCacheKey,
                        lastSuccessfulRefreshEpochMs = now,
                        lastAccessEpochMs = now,
                    ),
                )
                dao.upsertCommunityDiscoveryEntries(
                    normalizedItems.mapIndexed { index, item ->
                        CachedCommunityDiscoveryEntryEntity(
                            cacheKey = normalizedCacheKey,
                            communityId = item.community.id,
                            position = index,
                            payload = SubshellCacheCodec.encodeCommunity(item.community),
                            over18 = item.nsfw,
                        )
                    },
                )
                evictLeastRecentlyUsedCommunityDiscoveryLocked()
            }
        }
    }

    fun communityDiscoverySnapshot(
        cacheKey: String,
    ): CachedCommunityDiscoverySnapshot? = databaseCall {
        val normalizedCacheKey = cacheKey.trim()
        require(normalizedCacheKey.isNotEmpty()) {
            "Community discovery cache key cannot be blank"
        }
        val metadata = dao.communityDiscoveryList(normalizedCacheKey)
            ?: return@databaseCall null
        val now = clock.nowEpochMs()
        dao.upsertCommunityDiscoveryList(metadata.copy(lastAccessEpochMs = now))
        CachedCommunityDiscoverySnapshot(
            items = dao.communityDiscoveryEntries(normalizedCacheKey)
                .decodedAllOrNull { entity ->
                    CommunityDiscoveryItem(
                        community = SubshellCacheCodec.decodeCommunity(entity.payload),
                        nsfw = entity.over18,
                    )
                }
                ?: return@databaseCall null,
            lastSuccessfulRefreshEpochMs = metadata.lastSuccessfulRefreshEpochMs,
        )
    }

    fun cacheUsers(values: List<UserFixture>) {
        if (values.isEmpty()) return
        val now = clock.nowEpochMs()
        databaseCall {
            dao.upsertUsers(
                values.map { value ->
                    CachedUserEntity(
                        username = value.username,
                        payload = SubshellCacheCodec.encodeUser(value),
                        lastAccessEpochMs = now,
                    )
                },
            )
        }
    }

    fun users(request: RepositoryPageRequest): List<UserFixture> = databaseCall {
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        dao.users(offset, request.limit)
            .decodedAllOrNull { entity -> SubshellCacheCodec.decodeUser(entity.payload) }
            .orEmpty()
    }

    fun user(username: String): UserFixture? = databaseCall {
        dao.user(username.trim())?.payload?.let { payload ->
            decodeOrNull { SubshellCacheCodec.decodeUser(payload) }
        }
    }

    fun cacheInbox(values: List<InboxItem>) {
        if (values.isEmpty()) return
        val now = clock.nowEpochMs()
        databaseCall {
            dao.upsertInbox(
                values.map { value ->
                    CachedInboxEntity(
                        itemId = value.id,
                        payload = encodeInboxPayload(value),
                        lastAccessEpochMs = now,
                    )
                },
            )
        }
    }

    fun inbox(request: RepositoryPageRequest): List<InboxItem> = databaseCall {
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        dao.inbox(offset, request.limit)
            .decodedAllOrNull { entity -> decodeInboxPayload(entity.payload) }
            .orEmpty()
    }

    fun inboxItem(itemId: String): InboxItem? = databaseCall {
        dao.inboxItem(itemId)?.payload?.let { payload ->
            decodeOrNull { decodeInboxPayload(payload) }
        }
    }

    fun replaceLiveInboxSnapshot(
        accountStableId: String,
        items: List<InboxItem>,
        nextCursor: String?,
    ) {
        val account = accountStableId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        val normalizedItems = items.distinctBy(InboxItem::id)
        val normalizedCursor = nextCursor?.trim()?.takeIf(String::isNotEmpty)
        val now = clock.nowEpochMs()
        databaseCall {
            database.runInTransaction {
                writeLiveInboxSnapshotInTransaction(account, normalizedItems, normalizedCursor, now)
            }
        }
    }

    private fun writeLiveInboxSnapshotInTransaction(
        account: String,
        normalizedItems: List<InboxItem>,
        normalizedCursor: String?,
        now: Long,
    ) {
        dao.deleteLiveInboxEntries(account)
        dao.upsertLiveInboxList(
            CachedLiveInboxListEntity(
                accountStableId = account,
                nextCursor = normalizedCursor,
                lastSuccessfulRefreshEpochMs = now,
                lastAccessEpochMs = now,
            ),
        )
        if (normalizedItems.isNotEmpty()) {
            dao.upsertLiveInboxEntries(
                normalizedItems.mapIndexed { index, item ->
                    CachedLiveInboxEntryEntity(
                        accountStableId = account,
                        itemId = item.id,
                        position = index,
                        payload = encodeLiveInboxPayload(account, item),
                    )
                },
            )
        }
        // MED4A_REFRESH_KEEPS_LOCAL_SEEN_MARKS_V1 (OCB-500): a seen mark
        // kept after a failed server read survives the refresh; only
        // marks for items Reddit now reports as read are dropped.
        normalizedItems
            .filterNot(InboxItem::unread)
            .forEach { item -> dao.deleteLiveInboxSeen(account, item.id) }
    }

    /**
     * INBOXSSOT01_REFRESH_KEEPS_THE_OLDER_PAGES_V1: a refresh (the screen's or
     * the 15-minute background sync) writes the fresh first page on top of
     * the pages already stored instead of replacing them, so a reader who
     * scrolled down keeps the list while the inbox updates under it. Returns
     * the stored list.
     */
    fun refreshLiveInboxHead(
        accountStableId: String,
        fresh: List<InboxItem>,
        nextCursor: String?,
        completeSinceEpochSeconds: Long?,
        unreadItemIds: Set<String>? = null,
    ): CachedLiveInboxSnapshot? {
        val account = accountStableId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        val now = clock.nowEpochMs()
        // Read and write in one transaction, so nothing written between them
        // (a read mark from the writer) is lost.
        return databaseCall {
            database.runInTransaction<CachedLiveInboxSnapshot?> {
                val stored = readLiveInboxSnapshotInTransaction(account, touch = false)
                val (items, cursor) = refreshedLiveInboxHead(
                    storedItems = stored?.items.orEmpty(),
                    storedCursor = stored?.nextCursor,
                    freshItems = fresh.distinctBy(InboxItem::id),
                    freshCursor = nextCursor?.trim()?.takeIf(String::isNotEmpty),
                    completeSinceEpochSeconds = completeSinceEpochSeconds,
                    unreadItemIds = unreadItemIds,
                )
                writeLiveInboxSnapshotInTransaction(account, items, cursor, now)
                readLiveInboxSnapshotInTransaction(account, touch = false)
            }
        }
    }

    // INBOXFAST01_A_REFRESH_READS_ONLY_THE_FIRST_PAGES_V1: whether a refresh
    // has stored pages to keep below the fresh one.
    fun hasLiveInboxItems(accountStableId: String): Boolean {
        val account = accountStableId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        return databaseCall {
            dao.liveInboxList(account) != null && dao.liveInboxEntryCount(account) > 0
        }
    }

    fun appendLiveInboxPage(
        accountStableId: String,
        expectedCursor: String,
        items: List<InboxItem>,
        nextCursor: String?,
    ) {
        val account = accountStableId.trim()
        val cursor = expectedCursor.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        require(cursor.isNotEmpty()) { "Live inbox append cursor cannot be blank" }
        val normalizedCursor = nextCursor?.trim()?.takeIf(String::isNotEmpty)
        val now = clock.nowEpochMs()
        databaseCall {
            database.runInTransaction {
                val metadata = dao.liveInboxList(account)
                    ?: error("Live inbox append requires an existing snapshot")
                require(metadata.nextCursor == cursor) {
                    "Live inbox append cursor does not match the cached cursor"
                }
                val existing = dao.liveInboxEntries(account)
                val existingIds = existing.mapTo(hashSetOf()) { entity -> entity.itemId }
                val incoming = items.distinctBy(InboxItem::id)
                // INBOX04_APPEND_MERGES_MESSAGE_THREADS_V1: a thread already
                // stored is merged in place; an unreadable stored row is left.
                val merged = existing.mapNotNull { entity ->
                    val update = incoming.firstOrNull { item -> item.id == entity.itemId }
                        ?: return@mapNotNull null
                    val stored = runCatching { decodeLiveInboxPayload(entity) }
                        .getOrNull()
                        ?: return@mapNotNull null
                    val combined = mergeAppendedInboxItem(stored, update)
                    if (combined == stored) null else entity.copy(payload = encodeLiveInboxPayload(entity.accountStableId, combined))
                }
                if (merged.isNotEmpty()) {
                    dao.upsertLiveInboxEntries(merged)
                }
                val appended = incoming
                    .filterNot { item -> item.id in existingIds }
                if (appended.isNotEmpty()) {
                    dao.upsertLiveInboxEntries(
                        appended.mapIndexed { index, item ->
                            CachedLiveInboxEntryEntity(
                                accountStableId = account,
                                itemId = item.id,
                                position = existing.size + index,
                                payload = encodeLiveInboxPayload(account, item),
                            )
                        },
                    )
                    keepLiveInboxInTimeOrder(account)
                }
                dao.upsertLiveInboxList(
                    metadata.copy(
                        nextCursor = normalizedCursor,
                        lastSuccessfulRefreshEpochMs = now,
                        lastAccessEpochMs = now,
                    ),
                )
            }
        }
    }

    /**
     * INBOXORDER01_A_LATER_PAGE_TAKES_ITS_PLACE_IN_TIME_V1: a later inbox page
     * can hold items newer than stored rows near the end (an old thread that
     * only your sent history reached), so the list is put back in time order,
     * newest first, as Reddit's pages are. Rows without a time keep their
     * place relative to each other at the end; an unreadable row is left.
     */
    private fun keepLiveInboxInTimeOrder(account: String) {
        val entries = dao.liveInboxEntries(account)
        val timed = entries.map { entity ->
            entity to runCatching { decodeLiveInboxPayload(entity).createdEpochSeconds }
                .getOrElse { return }
        }
        val ordered = timed.sortedByDescending { (_, created) -> created ?: Long.MIN_VALUE }.map { (entity, _) -> entity }
        if (ordered == entries) return
        dao.deleteLiveInboxEntries(account)
        dao.upsertLiveInboxEntries(ordered.mapIndexed { index, entity -> entity.copy(position = index) })
    }

    fun liveInboxSnapshot(accountStableId: String): CachedLiveInboxSnapshot? =
        liveInboxSnapshot(accountStableId, touch = true)

    /**
     * INBOXSSOT01_THE_INBOX_FOLLOWS_ITS_CACHE_V1: the stored inbox, read again
     * whenever one of its tables changes (the background sync, a refresh, an
     * append, a read mark), the way Google's offline-first guide has the
     * screen observe the local source of truth. The read does not touch the
     * last access: that write would invalidate the table and read again
     * forever. Blocking reads; collect it off the main thread.
     */
    fun observeLiveInboxSnapshot(accountStableId: String): Flow<CachedLiveInboxSnapshot?> {
        val account = accountStableId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        return database.invalidationTracker
            .createFlow(
                "cached_live_inbox_lists",
                "cached_live_inbox_entries",
                "cached_live_inbox_seen",
                emitInitialState = true,
            )
            .map { liveInboxSnapshot(account, touch = false) }
            .distinctUntilChanged()
    }

    private fun liveInboxSnapshot(
        accountStableId: String,
        touch: Boolean,
    ): CachedLiveInboxSnapshot? = databaseCall {
        val account = accountStableId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        // CONC01_INBOX_READ_TOUCHES_ONLY_LAST_ACCESS_V1 (OCB-620): the snapshot is
        // read in one transaction and only the last access is written back, so
        // a commit from the other Room instance (inbox worker) is not reverted.
        database.runInTransaction<CachedLiveInboxSnapshot?> {
            readLiveInboxSnapshotInTransaction(account, touch)
        }
    }

    private fun readLiveInboxSnapshotInTransaction(
        account: String,
        touch: Boolean,
    ): CachedLiveInboxSnapshot? {
        val metadata = dao.liveInboxList(account) ?: return null
        if (touch) dao.touchLiveInboxList(account, clock.nowEpochMs())
        val items = dao.liveInboxEntries(account)
            .decodedAllOrNull { entity -> decodeLiveInboxPayload(entity) }
            ?: return null
        return CachedLiveInboxSnapshot(
            items = items,
            nextCursor = metadata.nextCursor,
            locallySeenIds = liveInboxSeenStillCovering(dao.liveInboxSeen(account), items),
            lastSuccessfulRefreshEpochMs = metadata.lastSuccessfulRefreshEpochMs,
        )
    }

    fun markLiveInboxSeen(accountStableId: String, itemId: String) {
        val account = accountStableId.trim()
        val item = itemId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        require(item.isNotEmpty()) { "Live inbox item ID cannot be blank" }
        databaseCall {
            dao.upsertLiveInboxSeen(
                CachedLiveInboxSeenEntity(
                    accountStableId = account,
                    itemId = item,
                    seenAtEpochMs = clock.nowEpochMs(),
                ),
            )
        }
    }

    fun markLiveInboxSeen(
        accountStableId: String,
        itemIds: Set<String>,
    ) {
        val account = accountStableId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        val normalizedIds = itemIds
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .toSet()
        if (normalizedIds.isEmpty()) return
        val now = clock.nowEpochMs()
        databaseCall {
            database.runInTransaction {
                normalizedIds.forEach { itemId ->
                    dao.upsertLiveInboxSeen(
                        CachedLiveInboxSeenEntity(
                            accountStableId = account,
                            itemId = itemId,
                            seenAtEpochMs = now,
                        ),
                    )
                }
            }
        }
    }

    fun clearLiveInboxSeen(accountStableId: String, itemId: String) {
        val account = accountStableId.trim()
        val item = itemId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        require(item.isNotEmpty()) { "Live inbox item ID cannot be blank" }
        databaseCall { dao.deleteLiveInboxSeen(account, item) }
    }

    // DATALAYER10: the seen set before an optimistic mark, so a rollback can
    // remove only what that mark added.
    fun liveInboxSeenIds(accountStableId: String): Set<String> {
        val account = accountStableId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        return databaseCall {
            dao.liveInboxSeen(account).mapTo(linkedSetOf()) { entity -> entity.itemId }
        }
    }

    fun clearLiveInboxSeen(accountStableId: String, itemIds: Set<String>) {
        val account = accountStableId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        val ids = itemIds.map(String::trim).filter(String::isNotEmpty)
        if (ids.isEmpty()) return
        databaseCall {
            database.runInTransaction {
                ids.forEach { itemId -> dao.deleteLiveInboxSeen(account, itemId) }
            }
        }
    }

    fun clearLiveInboxSeen(accountStableId: String) {
        val account = accountStableId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        databaseCall { dao.deleteLiveInboxSeenForAccount(account) }
    }

    fun markLiveInboxItemServerRead(accountStableId: String, itemId: String) {
        val account = accountStableId.trim()
        val item = itemId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        require(item.isNotEmpty()) { "Live inbox item ID cannot be blank" }
        databaseCall {
            database.runInTransaction {
                val entity = dao.liveInboxEntry(account, item) ?: return@runInTransaction
                val decoded = decodeOrNull { decodeLiveInboxPayload(entity) }
                if (decoded?.unread == true) {
                    dao.upsertLiveInboxEntries(
                        listOf(
                            entity.copy(
                                payload = encodeLiveInboxPayload(
                                    entity.accountStableId,
                                    decoded.copy(unread = false),
                                ),
                            ),
                        ),
                    )
                }
                dao.deleteLiveInboxSeen(account, item)
            }
        }
    }

    fun markAllLiveInboxServerRead(accountStableId: String) {
        val account = accountStableId.trim()
        require(account.isNotEmpty()) { "Live inbox account stable ID cannot be blank" }
        databaseCall {
            database.runInTransaction {
                val updated = dao.liveInboxEntries(account).map { entity ->
                    val decoded = decodeOrNull { decodeLiveInboxPayload(entity) }
                    if (decoded?.unread == true) {
                        entity.copy(
                            payload = encodeLiveInboxPayload(
                                entity.accountStableId,
                                decoded.copy(unread = false),
                            ),
                        )
                    } else {
                        entity
                    }
                }
                if (updated.isNotEmpty()) dao.upsertLiveInboxEntries(updated)
                dao.deleteLiveInboxSeenForAccount(account)
            }
        }
    }

    fun cacheComments(
        postId: String,
        values: List<Comment>,
    ) {
        val now = clock.nowEpochMs()
        databaseCall {
            database.runInTransaction {
                dao.deleteCommentsForPost(postId)
                dao.upsertComments(
                    values.mapIndexed { index, value ->
                        CachedCommentEntity(
                            commentId = value.id,
                            postId = postId,
                            position = index,
                            payload = SubshellCacheCodec.encodeComment(value),
                            lastAccessEpochMs = now,
                        )
                    },
                )
                // MED4B_COMMENT_CACHE_CAPPED_V1 (OCB-526): the comment cache was
                // never evicted and grew with every thread read.
                dao.evictCommentThreadsBeyond(maxCommentThreads)
            }
        }
    }

    fun comments(
        postId: String?,
        request: RepositoryPageRequest,
    ): List<Comment> = databaseCall {
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val entities = if (postId == null) {
            dao.comments(offset, request.limit)
        } else {
            dao.commentsForPost(postId, offset, request.limit)
        }
        entities
            .decodedAllOrNull { entity -> SubshellCacheCodec.decodeComment(entity.payload) }
            .orEmpty()
    }

    // COMMENTCACHE02_WHOLE_CACHED_THREAD_V1 (#137): cacheComments stores every
    // root of a thread, but a read with a page limit (100) dropped the roots past
    // it and the trailing "more" node; a read-modify-write then cached and showed
    // the cut thread. This reads every stored root, page by page, in one
    // transaction. An unreadable row is a miss for the whole thread (CACHE06).
    fun allComments(postId: String): List<Comment> = databaseCall {
        database.runInTransaction<List<Comment>> {
            val entities = mutableListOf<CachedCommentEntity>()
            while (true) {
                val page = dao.commentsForPost(postId, entities.size, RepositoryPageRequest.MAX_LIMIT)
                entities += page
                if (page.size < RepositoryPageRequest.MAX_LIMIT) break
            }
            entities
                .decodedAllOrNull { entity -> SubshellCacheCodec.decodeComment(entity.payload) }
                .orEmpty()
        }
    }

    /**
     * COMMENTSSOT01_THE_THREAD_FOLLOWS_ITS_CACHE_V1 (#244): the stored thread,
     * read again whenever `cached_comments` changes (a refresh, "load more", a
     * posted reply, an edit, a delete), the way Google's offline-first guide
     * has the screen observe the local source of truth. Reads only, so it does
     * not wake itself. Blocking reads; collect it off the main thread.
     */
    /**
     * FEEDSSOT01_FEEDS_FOLLOW_THE_STORE_V1: a signal per committed write to
     * the stored posts or to a query's post list (no initial one). A feed
     * read touches only `cached_queries`, so reading after a signal does not
     * signal again.
     */
    fun postStoreChanges(): Flow<Unit> =
        database.invalidationTracker
            .createFlow("cached_posts", "cached_query_entries", emitInitialState = false)
            .map { }

    /**
     * LISTSSOT01_LISTS_FOLLOW_THE_STORE_V1 (#244): one signal when what the
     * stored community, user or (signed-out) inbox lists hold changes. Their
     * reads write what the backend returned, so a rewrite of the same rows is
     * not a change; otherwise a reader that re-reads on the signal would wake
     * itself for ever. Compared on the IO dispatcher. The first signal is the
     * state when observing starts (a write just before it is not lost).
     */
    fun listStoreChanges(): Flow<Unit> =
        database.invalidationTracker
            .createFlow("cached_communities", "cached_users", "cached_inbox", emitInitialState = true)
            .map { databaseCall { dao.storedListPayloads() }.hashCode() }
            .distinctUntilChanged()
            .map { }
            .flowOn(kotlinx.coroutines.Dispatchers.IO)

    fun observeComments(postId: String): Flow<List<Comment>> =
        database.invalidationTracker
            .createFlow("cached_comments", emitInitialState = true)
            .map { allComments(postId) }
            .distinctUntilChanged()

    /**
     * COMMENTSSOT01_LOCAL_WRITES_REACH_THE_CACHE_V1: rewrites each stored
     * thread in [postIds] with [transform] in one transaction (null or an
     * unchanged list leaves it). An edit, delete or moderation used to change
     * only the screen's copy, so the cached thread showed the old body on the
     * next open, and the thread's other sorts never had it.
     */
    fun updateStoredComments(
        postIds: Collection<String>,
        transform: (List<Comment>) -> List<Comment>?,
    ) {
        if (postIds.isEmpty()) return
        val now = clock.nowEpochMs()
        databaseCall {
            database.runInTransaction {
                postIds.distinct().forEach { postId ->
                    val stored = dao.storedThread(postId) ?: return@forEach
                    if (stored.isEmpty()) return@forEach
                    val updated = transform(stored) ?: return@forEach
                    if (updated == stored) return@forEach
                    dao.deleteCommentsForPost(postId)
                    dao.upsertComments(
                        updated.mapIndexed { index, value ->
                            CachedCommentEntity(
                                commentId = value.id,
                                postId = postId,
                                position = index,
                                payload = SubshellCacheCodec.encodeComment(value),
                                lastAccessEpochMs = now,
                            )
                        },
                    )
                }
            }
        }
    }

    private fun SubshellCacheDao.storedThread(postId: String): List<Comment>? {
        val entities = mutableListOf<CachedCommentEntity>()
        while (true) {
            val page = commentsForPost(postId, entities.size, RepositoryPageRequest.MAX_LIMIT)
            entities += page
            if (page.size < RepositoryPageRequest.MAX_LIMIT) break
        }
        return entities.decodedAllOrNull { entity -> SubshellCacheCodec.decodeComment(entity.payload) }
    }

    fun cacheProfileComments(
        username: String,
        values: List<ProfileCommentFixture>,
    ) {
        val now = clock.nowEpochMs()
        databaseCall {
            database.runInTransaction {
                dao.deleteProfileComments(username)
                dao.upsertProfileComments(
                    values.mapIndexed { index, value ->
                        CachedProfileCommentEntity(
                            commentId = value.id,
                            username = username,
                            postId = value.postId,
                            position = index,
                            payload = SubshellCacheCodec.encodeProfileComment(value),
                            lastAccessEpochMs = now,
                        )
                    },
                )
                dao.evictProfileCommentListsBeyond(maxProfileCommentLists)
            }
        }
    }

    // LOW3_PROFILE_COMMENT_APPEND_WRITES_ONLY_NEW_ROWS_V1 (OCB-519): a later
    // page adds only the comments the list does not hold yet, after its last
    // position, instead of re-encoding and rewriting the whole list. Returns
    // the comments it added, in page order.
    fun appendProfileComments(
        username: String,
        values: List<ProfileCommentFixture>,
    ): List<ProfileCommentFixture> {
        val now = clock.nowEpochMs()
        return databaseCall {
            database.runInTransaction<List<ProfileCommentFixture>> {
                val known = dao.profileCommentIds(username).toHashSet()
                val added = values.filter { value -> known.add(value.id) }
                val start = (dao.maxProfileCommentPosition(username) ?: -1) + 1
                dao.upsertProfileComments(
                    added.mapIndexed { index, value ->
                        CachedProfileCommentEntity(
                            commentId = value.id,
                            username = username,
                            postId = value.postId,
                            position = start + index,
                            payload = SubshellCacheCodec.encodeProfileComment(value),
                            lastAccessEpochMs = now,
                        )
                    },
                )
                dao.evictProfileCommentListsBeyond(maxProfileCommentLists)
                added
            }
        }
    }

    /**
     * PROFILESSOT01_HISTORY_FOLLOWS_ITS_CACHE_V1 (#244): one stored comment
     * history (all its rows), read again whenever `cached_profile_comments`
     * changes. Reads only. Blocking reads; collect it off the main thread.
     */
    fun observeProfileComments(username: String): Flow<List<ProfileCommentFixture>> =
        database.invalidationTracker
            .createFlow("cached_profile_comments", emitInitialState = true)
            .map {
                databaseCall {
                    database.runInTransaction<List<ProfileCommentFixture>> {
                        val entities = mutableListOf<CachedProfileCommentEntity>()
                        while (true) {
                            val page = dao.profileComments(username, entities.size, RepositoryPageRequest.MAX_LIMIT)
                            entities += page
                            if (page.size < RepositoryPageRequest.MAX_LIMIT) break
                        }
                        entities
                            .decodedAllOrNull { entity -> SubshellCacheCodec.decodeProfileComment(entity.payload) }
                            .orEmpty()
                    }
                }
            }
            .distinctUntilChanged()

    /**
     * PROFILESSOT01_HISTORY_KEEPS_EDITS_AND_DELETES_V1: a confirmed edit or
     * delete of one comment reaches every stored history that lists it
     * ([commentIds] are its spellings); [transform] gives the new row, or null
     * to drop it (Reddit leaves a deleted comment out of the history). An
     * unreadable row is left.
     */
    fun updateProfileComment(
        commentIds: Collection<String>,
        transform: (ProfileCommentFixture) -> ProfileCommentFixture?,
    ) {
        if (commentIds.isEmpty()) return
        databaseCall {
            database.runInTransaction {
                dao.profileCommentRows(commentIds.distinct()).forEach { entity ->
                    val stored = runCatching { SubshellCacheCodec.decodeProfileComment(entity.payload) }
                        .getOrNull() ?: return@forEach
                    val updated = transform(stored)
                    if (updated == null) {
                        dao.deleteProfileComment(entity.username, entity.commentId)
                    } else if (updated != stored) {
                        dao.upsertProfileComments(
                            listOf(entity.copy(payload = SubshellCacheCodec.encodeProfileComment(updated))),
                        )
                    }
                }
            }
        }
    }

    fun profileComments(
        username: String?,
        request: RepositoryPageRequest,
    ): List<ProfileCommentFixture> = databaseCall {
        val offset = request.cursor?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val entities = if (username == null) {
            dao.profileComments(offset, request.limit)
        } else {
            dao.profileComments(username, offset, request.limit)
        }
        entities
            .decodedAllOrNull { entity -> SubshellCacheCodec.decodeProfileComment(entity.payload) }
            .orEmpty()
    }

    fun persistLocalMutation(
        mutationKey: String,
        kind: String,
        subjectId: String,
        payload: String,
    ) {
        val now = clock.nowEpochMs()
        databaseCall {
            dao.upsertLocalMutation(
                LocalMutationEntity(
                    mutationKey = mutationKey,
                    kind = kind,
                    subjectId = subjectId,
                    payload = payload,
                    updatedAtEpochMs = now,
                ),
            )
        }
    }

    fun restoredLocalMutations(): List<RestoredLocalMutation> = databaseCall {
        dao.localMutations().map { entity ->
            RestoredLocalMutation(
                mutationKey = entity.mutationKey,
                kind = entity.kind,
                subjectId = entity.subjectId,
                payload = entity.payload,
                updatedAtEpochMs = entity.updatedAtEpochMs,
            )
        }
    }

    /**
     * MED4A_LOGOUT_REMOVES_ACCOUNT_CACHE_V1 (OCB-527): what this cache holds
     * for one signed-in account (its inbox and seen marks, subscriptions,
     * account-scoped feeds and their post rows, comment threads, profile
     * comments) is deleted when the account is logged out. Shared, public
     * rows (communities, users, public feeds) stay.
     */
    // Every row of the post (unscoped and per account) and its places in every
    // cached list; positions keep their order with a gap.
    override fun removeDeletedPost(postId: String) {
        val bare = postId.trim().removePrefix("t3_").takeIf(String::isNotEmpty) ?: return
        databaseCall {
            database.runInTransaction {
                listOf(bare, "t3_$bare").forEach { id ->
                    dao.deleteQueryEntriesForPost(id, "$CACHED_POST_ROW_SEPARATOR$id")
                    dao.deletePostRows(id, "$CACHED_POST_ROW_SEPARATOR$id")
                    dao.deleteOfflineKeptForPost(id, "$CACHED_POST_ROW_SEPARATOR$id")
                }
            }
        }
    }

    override fun removeAccount(accountStableId: String) {
        val account = accountStableId.trim()
        if (account.isEmpty()) return
        val scoped = RepositoryQueryKey("x")
            .scopedToAccount(account, AccountSessionSource.AUTHENTICATED)
            .value
            .removeSuffix("x")
        val profileComments = "account|$account|"
        databaseCall {
            database.runInTransaction {
                dao.deleteLiveInboxEntries(account)
                dao.deleteLiveInboxList(account)
                dao.deleteLiveInboxSeenForAccount(account)
                dao.deleteSubscriptions(account)
                dao.deleteSubscriptionList(account)
                dao.deleteOfflineKeptWithPrefix(scoped)
                dao.deleteQueryEntriesWithPrefix(scoped)
                dao.deleteQueriesWithPrefix(scoped)
                dao.deletePostsWithPrefix(scoped)
                dao.deleteCommentsWithPrefix(scoped)
                dao.deleteProfileCommentsWithPrefix(profileComments)
            }
        }
    }

    fun clearRemoteCache() {
        databaseCall {
            database.runInTransaction {
                dao.deleteAllOfflineKept()
                dao.deleteAllQueryEntries()
                dao.deleteAllQueries()
                dao.deleteAllPosts()
                dao.deleteCommunities()
                dao.deleteAllSubscriptions()
                dao.deleteAllSubscriptionLists()
                dao.deleteAllCommunityDiscoveryEntries()
                dao.deleteAllCommunityDiscoveryLists()
                dao.deleteUsers()
                dao.deleteInbox()
                dao.deleteAllLiveInboxEntries()
                dao.deleteAllLiveInboxLists()
                dao.deleteAllLiveInboxSeen()
                dao.deleteComments()
                dao.deleteProfileComments()
            }
        }
    }

    /**
     * OFFLINENIGHT01_A_COPY_GROWS_BY_NIGHT_AND_SHRINKS_BY_AGE_V1: tonight's [posts] first, then the
     * earlier ones saved at [keepSince] or later, in the order they had. Written in one transaction
     * and only with posts in hand, so a failed night leaves the copy as it was. [threadKey] names
     * the stored comments of a post; they are kept as long as the post is.
     */
    fun saveOfflineCopy(
        queryKey: RepositoryQueryKey,
        posts: List<Post>,
        savedAtEpochMs: Long,
        keepSince: Long,
        threadKey: (postId: String) -> String,
    ) {
        require(queryKey.isAuthenticatedAccountScoped) { "An offline copy belongs to an account" }
        if (posts.isEmpty()) return
        databaseCall {
            database.runInTransaction {
                val fresh = posts.distinctBy(Post::id)
                dao.upsertPosts(
                    fresh.map { post ->
                        val rowKey = cachedPostRowKey(queryKey, post.id)
                        CachedPostEntity(rowKey, encodePostPayload(rowKey, post), clock.nowEpochMs())
                    },
                )
                val freshKept = fresh.map { post ->
                    OfflineKeptPostEntity(
                        queryKey = queryKey.value,
                        postId = cachedPostRowKey(queryKey, post.id),
                        threadKey = threadKey(post.id),
                        savedAtEpochMs = savedAtEpochMs,
                    )
                }
                val freshIds = freshKept.mapTo(hashSetOf()) { it.postId }
                val earlier = keptInOrderLocked(queryKey.value)
                    .filter { it.postId !in freshIds && it.savedAtEpochMs >= keepSince }
                writeOfflineCopyLocked(
                    queryKey.value,
                    (freshKept + earlier).take(MAX_OFFLINE_COPY_POSTS),
                    savedAtEpochMs,
                )
            }
        }
    }

    /** The posts of an offline copy; a row that cannot be read is left out, not the whole copy. */
    fun offlineCopy(queryKey: RepositoryQueryKey): CachedOfflineCopy? = databaseCall {
        database.runInTransaction<CachedOfflineCopy?> {
            val query = dao.queryMetadata(queryKey.value) ?: return@runInTransaction null
            val posts = dao.queryPosts(queryKey.value, offset = 0, limit = dao.queryEntryCount(queryKey.value))
                .mapNotNull(::decodePostOrNull)
            CachedOfflineCopy(posts, query.lastSuccessfulRefreshEpochMs)
        }
    }

    /** Every offline copy of every account, for what is kept beside the database (pictures). */
    fun offlineCopies(): List<CachedOfflineCopy> =
        databaseCall { dao.offlineCopyKeys(prefix = "") }
            .mapNotNull { key -> offlineCopy(RepositoryQueryKey(key)) }

    /** The space the account's saved posts and comments take, pictures not counted. */
    fun offlineCopyBytes(accountStableId: String): Long = databaseCall {
        val prefix = offlineCopyPrefix(accountStableId)
        dao.offlineKeptPostBytes(prefix) + dao.offlineKeptCommentBytes(prefix)
    }

    /** Takes posts last saved before [keepSince] out of every copy of the account. */
    fun expireOfflineCopies(accountStableId: String, keepSince: Long) {
        val prefix = offlineCopyPrefix(accountStableId)
        databaseCall {
            database.runInTransaction {
                dao.offlineCopyKeys(prefix).forEach { key ->
                    val kept = keptInOrderLocked(key)
                    val staying = kept.filter { it.savedAtEpochMs >= keepSince }
                    if (staying.size == kept.size) return@forEach
                    if (staying.isEmpty()) {
                        removeOfflineCopyLocked(key)
                    } else {
                        writeOfflineCopyLocked(key, staying, requireNotNull(dao.queryMetadata(key)).lastSuccessfulRefreshEpochMs)
                    }
                }
                forgetUnkeptLocked()
            }
        }
    }

    fun removeOfflineCopy(queryKey: RepositoryQueryKey) = databaseCall {
        database.runInTransaction {
            removeOfflineCopyLocked(queryKey.value)
            forgetUnkeptLocked()
        }
    }

    fun removeOfflineCopies(accountStableId: String) = databaseCall {
        database.runInTransaction {
            dao.offlineCopyKeys(offlineCopyPrefix(accountStableId)).forEach(::removeOfflineCopyLocked)
            forgetUnkeptLocked()
        }
    }

    private fun keptInOrderLocked(queryKey: String): List<OfflineKeptPostEntity> {
        val kept = dao.offlineKept(queryKey).associateBy(OfflineKeptPostEntity::postId)
        return dao.queryPostIdsInOrder(queryKey).mapNotNull(kept::get)
    }

    private fun writeOfflineCopyLocked(queryKey: String, kept: List<OfflineKeptPostEntity>, savedAtEpochMs: Long) {
        val generation = (dao.queryMetadata(queryKey)?.generation ?: 0) + 1
        dao.deleteQueryEntries(queryKey)
        dao.deleteOfflineKept(queryKey)
        dao.upsertQuery(
            CachedQueryEntity(
                queryKey = queryKey,
                generation = generation,
                nextCursor = null,
                lastSuccessfulRefreshEpochMs = savedAtEpochMs,
                lastAccessEpochMs = clock.nowEpochMs(),
                terminal = true,
            ),
        )
        dao.insertQueryEntries(
            kept.mapIndexed { index, post -> CachedQueryEntryEntity(queryKey, post.postId, index, generation) },
        )
        dao.upsertOfflineKept(kept)
        forgetUnkeptLocked()
    }

    private fun removeOfflineCopyLocked(queryKey: String) {
        dao.deleteOfflineKept(queryKey)
        dao.deleteQueryEntries(queryKey)
        dao.deleteQuery(queryKey)
    }

    /** What no copy keeps any more is ordinary cache again, under its limits. */
    private fun forgetUnkeptLocked() {
        dao.deleteOrphanPosts()
        dao.evictCommentThreadsBeyond(maxCommentThreads)
    }

    fun diagnostics(): SubshellCacheDiagnostics = databaseCall {
        SubshellCacheDiagnostics(
            queryCount = dao.queryCount(),
            queryEntryCount = dao.queryEntryCount(),
            postCount = dao.postCount(),
            localMutationCount = dao.localMutationCount(),
        )
    }

    fun queryMetadata(queryKey: RepositoryQueryKey): SubshellCacheQueryMetadata? =
        databaseCall {
            dao.queryMetadata(queryKey.value)?.let { entity ->
                SubshellCacheQueryMetadata(
                    generation = entity.generation,
                    nextCursor = entity.nextCursor,
                    terminal = entity.terminal,
                    lastSuccessfulRefreshEpochMs = entity.lastSuccessfulRefreshEpochMs,
                )
            }
        }

    private fun evictLeastRecentlyUsedCommunityDiscoveryLocked() {
        while (dao.communityDiscoveryListCount() > DEFAULT_MAX_COMMUNITY_DISCOVERY_COUNT) {
            val oldestKey = dao.communityDiscoveryKeysByLeastRecentAccess().firstOrNull()
                ?: return
            dao.deleteCommunityDiscoveryEntries(oldestKey)
            dao.deleteCommunityDiscoveryList(oldestKey)
        }
    }

    private fun writePostPage(
        request: RepositoryPageRequest,
        posts: List<Post>,
        nextCursor: String?,
        successfulRefreshEpochMs: Long,
        requireStoredAppendCursor: Boolean = false,
    ): CachedPostPageWrite? {
        val now = clock.nowEpochMs()
        return databaseCall {
            database.runInTransaction<CachedPostPageWrite?> {
                val existingQuery = dao.queryMetadata(request.queryKey.value)
                if (
                    requireStoredAppendCursor &&
                    request.operation == RepositoryLoadOperation.APPEND &&
                    existingQuery?.nextCursor?.trim()?.takeIf(String::isNotEmpty) !=
                    request.cursor?.trim()?.takeIf(String::isNotEmpty)
                ) {
                    return@runInTransaction null
                }
                val generation = when (request.operation) {
                    RepositoryLoadOperation.REFRESH -> (existingQuery?.generation ?: 0) + 1
                    RepositoryLoadOperation.INITIAL,
                    RepositoryLoadOperation.APPEND,
                    -> existingQuery?.generation ?: 0
                }

                // CACHE05_ACCOUNT_SCOPED_POST_ROWS_V1
                dao.upsertPosts(
                    posts.map { post ->
                        val rowKey = cachedPostRowKey(request.queryKey, post.id)
                        CachedPostEntity(
                            postId = rowKey,
                            payload = encodePostPayload(rowKey, post),
                            lastAccessEpochMs = now,
                        )
                    },
                )

                if (request.operation != RepositoryLoadOperation.APPEND) {
                    dao.deleteQueryEntries(request.queryKey.value)
                }

                // Entries written before CACHE05 point at unscoped rows; both
                // forms name the same post.
                val existingIds = if (request.operation == RepositoryLoadOperation.APPEND) {
                    dao.queryPostIds(request.queryKey.value).mapTo(hashSetOf(), ::cachedPostIdOfRowKey)
                } else {
                    hashSetOf()
                }
                var position = if (request.operation == RepositoryLoadOperation.APPEND) {
                    (dao.maxQueryPosition(request.queryKey.value) ?: -1) + 1
                } else {
                    0
                }
                val entries = posts.mapNotNull { post ->
                    if (!existingIds.add(post.id)) {
                        null
                    } else {
                        CachedQueryEntryEntity(
                            queryKey = request.queryKey.value,
                            postId = cachedPostRowKey(request.queryKey, post.id),
                            position = position++,
                            generation = generation,
                        )
                    }
                }

                dao.upsertQuery(
                    CachedQueryEntity(
                        queryKey = request.queryKey.value,
                        generation = generation,
                        nextCursor = nextCursor,
                        lastSuccessfulRefreshEpochMs = if (
                            request.operation == RepositoryLoadOperation.APPEND &&
                            existingQuery != null
                        ) {
                            existingQuery.lastSuccessfulRefreshEpochMs
                        } else {
                            successfulRefreshEpochMs
                        },
                        lastAccessEpochMs = now,
                        terminal = nextCursor == null,
                    ),
                )
                dao.insertQueryEntries(entries)
                transactionObserver.beforeCommit(request.queryKey)
                evictLeastRecentlyUsedQueriesLocked()
                dao.deleteOrphanPosts()
                CachedPostPageWrite(
                    storedItemCount = dao.queryEntryCount(request.queryKey.value),
                    generation = generation,
                    remoteNextCursor = nextCursor,
                    terminal = nextCursor == null,
                )
            }
        }
    }

    private fun writeEmptyPostPage(
        request: RepositoryPageRequest,
        successfulRefreshEpochMs: Long,
    ) {
        val now = clock.nowEpochMs()
        databaseCall {
            database.runInTransaction {
                val existingQuery = dao.queryMetadata(request.queryKey.value)
                val generation = when (request.operation) {
                    RepositoryLoadOperation.REFRESH -> (existingQuery?.generation ?: 0) + 1
                    RepositoryLoadOperation.INITIAL,
                    RepositoryLoadOperation.APPEND,
                    -> existingQuery?.generation ?: 0
                }
                if (request.operation != RepositoryLoadOperation.APPEND) {
                    dao.deleteQueryEntries(request.queryKey.value)
                }
                dao.upsertQuery(
                    CachedQueryEntity(
                        queryKey = request.queryKey.value,
                        generation = generation,
                        nextCursor = null,
                        lastSuccessfulRefreshEpochMs = if (
                            request.operation == RepositoryLoadOperation.APPEND &&
                            existingQuery != null
                        ) {
                            existingQuery.lastSuccessfulRefreshEpochMs
                        } else {
                            successfulRefreshEpochMs
                        },
                        lastAccessEpochMs = now,
                        terminal = true,
                    ),
                )
                transactionObserver.beforeCommit(request.queryKey)
                evictLeastRecentlyUsedQueriesLocked()
                dao.deleteOrphanPosts()
            }
        }
    }

    // FEEDAUDIT01_A_FEED_IN_USE_IS_NEVER_EVICTED_V1 (code review 2026-11-23): the limit covers
    // every feed, sort, search and linked post of every account. A list read in this process (a
    // feed on screen, or one the reader can go back to) is never evicted: Home was, and then read
    // back as nothing, so the screen went blank and a page further reported the end of the feed.
    // The limit applies to the rest; the next process starts with nothing read.
    private val readInThisProcess: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun evictLeastRecentlyUsedQueriesLocked() {
        val queryKeys = dao.queryKeysByLeastRecentAccess()
        val removeCount = (queryKeys.size - maxQueryCount).coerceAtLeast(0)
        queryKeys.filterNot(readInThisProcess::contains).take(removeCount).forEach(dao::deleteQuery)
    }

    private fun <T> databaseCall(block: () -> T): T {
        if (Thread.currentThread().name == "subshell-data03-room") {
            return block()
        }
        return executor.submit(Callable(block)).get()
    }

    override fun close() {
        sweepTimer.shutdownNow()
        executor.shutdown()
        executor.awaitTermination(5, TimeUnit.SECONDS)
        if (ownsDatabase) {
            database.close()
        }
    }

    companion object {
        const val DEFAULT_MAX_QUERY_COUNT = 24
        const val DEFAULT_FRESH_FOR_MS = 15 * 60 * 1_000L
        private const val DEFAULT_MAX_COMMUNITY_DISCOVERY_COUNT = 12
        const val DEFAULT_MAX_COMMENT_THREADS = 200
        const val DEFAULT_MAX_PROFILE_COMMENT_LISTS = 50
    }
}

// CACHE05_ACCOUNT_SCOPED_POST_ROWS_V1: a post row carries per-account state
// (vote, saved), so account-scoped feeds store their rows under
// "<account scope>|post|<post id>" instead of sharing one row per post across
// accounts. Other feeds keep the plain post id. Schema and codec unchanged.
internal fun cachedPostRowKey(queryKey: RepositoryQueryKey, postId: String): String {
    if (!queryKey.isAuthenticatedAccountScoped) return postId
    val accountScope = queryKey.value.split('|', limit = 4).take(3).joinToString("|")
    return "$accountScope$CACHED_POST_ROW_SEPARATOR$postId"
}

internal fun accountScopedPostRowKey(accountStableId: String, postId: String): String =
    cachedPostRowKey(
        RepositoryQueryKey("post").scopedToAccount(
            stableId = accountStableId,
            source = AccountSessionSource.AUTHENTICATED,
        ),
        postId,
    )

// LINKEDPOST01_A_POST_OPENED_FROM_A_LINK_IS_STORED_V1: one list per post and account.
internal fun linkedPostQueryKey(accountStableId: String, postId: String): RepositoryQueryKey =
    RepositoryQueryKey("linked-post|${postId.replace("%", "%25").replace("|", "%7c")}")
        .scopedToAccount(stableId = accountStableId, source = AccountSessionSource.AUTHENTICATED)

/**
 * OFFLINENIGHT01_A_COPY_IS_A_LIST_OF_ITS_OWN_V1: the offline copy of one source, apart from the
 * stored feed the reader scrolls, so saving at night never moves their place or replaces it.
 */
internal fun offlineCopyQueryKey(accountStableId: String, sourceKey: String): RepositoryQueryKey =
    RepositoryQueryKey("$OFFLINE_COPY_TOKEN${sourceKey.replace("%", "%25").replace("|", "%7c")}")
        .scopedToAccount(stableId = accountStableId, source = AccountSessionSource.AUTHENTICATED)

private fun offlineCopyPrefix(accountStableId: String): String =
    RepositoryQueryKey(OFFLINE_COPY_TOKEN)
        .scopedToAccount(stableId = accountStableId, source = AccountSessionSource.AUTHENTICATED)
        .value

/**
 * OFFLINENIGHT02_A_COPY_HAS_A_LIMIT_V1: what one source keeps at most, whatever "Keep for" says:
 * the pictures have a limit of their own, the comments of a month of nights would have none.
 */
internal const val MAX_OFFLINE_COPY_POSTS = 200

private const val OFFLINE_COPY_TOKEN = "offline-copy|"

internal fun cachedPostIdOfRowKey(rowKey: String): String =
    rowKey.substringAfterLast(CACHED_POST_ROW_SEPARATOR)

private const val CACHED_POST_ROW_SEPARATOR = "|post|"

/**
 * SECHARDEN09_A_ROW_IS_BOUND_TO_ITS_ACCOUNT_V1: what an account-scoped post row is bound to: the
 * account scope its key starts with ("account|authenticated|<id>", as [cachedPostRowKey] made it).
 */
internal fun postRowAccount(rowKey: String): String = rowKey.substringBefore(CACHED_POST_ROW_SEPARATOR)

/**
 * SECHARDEN09REVIEW01_A_ROW_WITHOUT_AN_ACCOUNT_LEAVES_THE_SWEEP_V1 (review): a row with no account
 * can never be bound, so the sweep marks it "could not be sealed" (a cache miss) instead of
 * keeping it, which held both markers back for good.
 */
private fun boundAccount(account: String): String {
    require(account.isNotBlank()) { "A cache row without an account cannot be bound to one" }
    return account
}

// PRIVATECACHE04: the sweep seals at most this many rows per step and stops adding rows to a step
// after this long; one seal call slower than DEFAULT_STUCK_SEAL_OP_MS ends the sweep.
private const val SWEEP_STEP_ROWS = 25
private const val SWEEP_STEP_BUDGET_MS = 250L
internal const val DEFAULT_STUCK_SEAL_OP_MS = 3_000L
internal const val DEFAULT_LEGACY_SWEEP_DELAY_MS = 15_000L
internal const val DEFAULT_LEGACY_SWEEP_GAP_MS = 750L
private const val SWEEP_BUSY_RETRY_MS = 1_000L

// MED4B_ONE_RUNTIME_CACHE_STORE_PER_PROCESS_V1 (OCB-578/619): every
// AuthApplicationRuntime (the UI's and each inbox worker run) opened its own
// Room database and executor thread and never closed them. The runtime's
// store is now one per process, like the repository's.
private object ProcessRuntimeCacheStore {
    @Volatile
    var context: android.content.Context? = null

    @Volatile
    var store: RoomSubshellCacheStore? = null
}

internal fun processRuntimeCacheStore(context: android.content.Context): RoomSubshellCacheStore {
    val appContext = context.applicationContext
    ProcessRuntimeCacheStore.store
        ?.takeIf { ProcessRuntimeCacheStore.context === appContext }
        ?.let { return it }
    return synchronized(ProcessRuntimeCacheStore) {
        ProcessRuntimeCacheStore.store
            ?.takeIf { ProcessRuntimeCacheStore.context === appContext }
            ?: RoomSubshellCacheStore(
                database = SubshellCacheDatabase.processShared(appContext),
                ownsDatabase = false,
            ).also { created ->
                ProcessRuntimeCacheStore.context = appContext
                ProcessRuntimeCacheStore.store = created
            }
    }
}

/**
 * ISSUE305_A_SEEN_MARK_COVERS_WHAT_WAS_THERE_V1 (#305, owner's choice): a seen
 * mark kept after a failed server read (INBOXM3A2R2C1, MED4A) is per item, and
 * a message thread's item is the thread, so one failed mark-read silenced
 * every later message in it (no notification, never unread). A mark now only
 * covers what the item held when it was seen: when the item's newest message
 * is later than the mark (beyond [SEEN_MARK_CLOCK_SLACK_MS] for the phone's
 * clock against Reddit's), the item counts as unseen again. The rows and
 * their format are unchanged.
 */
internal fun liveInboxSeenStillCovering(
    seen: List<CachedLiveInboxSeenEntity>,
    items: List<io.github.brealorg.subshell.model.InboxItem>,
): LinkedHashSet<String> {
    val newestById = items.associate { item -> item.id to item.createdEpochSeconds }
    return seen
        .filter { mark ->
            val newestSeconds = newestById[mark.itemId] ?: return@filter true
            newestSeconds * 1_000L <= mark.seenAtEpochMs + SEEN_MARK_CLOCK_SLACK_MS
        }
        .mapTo(linkedSetOf()) { mark -> mark.itemId }
}

internal const val SEEN_MARK_CLOCK_SLACK_MS = 120_000L
