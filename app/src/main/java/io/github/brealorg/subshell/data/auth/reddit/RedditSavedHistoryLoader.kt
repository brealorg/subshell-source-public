package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.RepositoryLoadOperation
import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.auth.AuthProfileHistoryCapability
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditSavedHistoryFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditSavedHistoryLoader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditSavedHistoryResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditSavedHistorySnapshot
import io.github.brealorg.subshell.data.auth.OAuthEndpointResult
import io.github.brealorg.subshell.data.auth.toFailureDetails
import io.github.brealorg.subshell.data.cache.SavedHistoryAppendNeedsRefreshException
import io.github.brealorg.subshell.data.cache.RedditSavedHistoryCacheStore
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.error.LocalFailureKind
import io.github.brealorg.subshell.data.error.failureDetailsOrNull
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.data.network.reddit.RedditAccountHistoryNetworkDataSource
import io.github.brealorg.subshell.data.network.reddit.RedditListingNetworkDataSource
import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import io.github.brealorg.subshell.data.network.reddit.readSavedItemAnswer
import io.github.brealorg.subshell.data.normalizeRedditUsername
import io.github.brealorg.subshell.data.redditMixedSavedHistoryQueryKey
import io.github.brealorg.subshell.data.savedlibrary.SavedItemAnswer
import io.github.brealorg.subshell.data.savedlibrary.SavedLibraryEntry
import io.github.brealorg.subshell.data.savedlibrary.SavedLibraryStore
import io.github.brealorg.subshell.data.savedlibrary.toAskAbout
import io.github.brealorg.subshell.data.savedlibrary.withPage
import io.github.brealorg.subshell.data.savedlibrary.withWholeList
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.Call

internal class RedditSavedHistoryLoader(
    private val callFactory: Call.Factory,
    private val endpoint: NetworkEndpoint,
    private val userAgent: String,
    private val cacheStore: RedditSavedHistoryCacheStore,
    private val capability: AuthProfileHistoryCapability,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val library: SavedLibraryStore? = null,
    private val nowEpochMillis: () -> Long = System::currentTimeMillis,
) : AuthenticatedRedditSavedHistoryLoader {
    private val loadMutex = Mutex()
    private val wholeListMutex = Mutex()

    override suspend fun cached(
        accountStableId: String,
        username: String,
    ): AuthenticatedRedditSavedHistoryResult = withContext(ioDispatcher) {
        val identity = normalizedIdentity(accountStableId, username)
            ?: return@withContext failed(
                AuthenticatedRedditSavedHistoryFailureKind.PROTOCOL,
            )
        val queryKey = redditMixedSavedHistoryQueryKey(
            accountStableId = identity.first,
            username = identity.second,
        )
        val cached = try {
            cacheStore.read(queryKey)
        } catch (_: Exception) {
            return@withContext failed(
                kind = AuthenticatedRedditSavedHistoryFailureKind.STORAGE,
                retryable = true,
            )
        } ?: return@withContext AuthenticatedRedditSavedHistoryResult.NotCached

        AuthenticatedRedditSavedHistoryResult.Loaded(
            snapshot = AuthenticatedRedditSavedHistorySnapshot(
                items = cached.items,
                nextCursor = cached.nextCursor,
            ),
            fromCache = true,
        )
    }

    override suspend fun synchronize(
        accountStableId: String,
        username: String,
    ): AuthenticatedRedditSavedHistoryResult = withContext(ioDispatcher) {
        loadMutex.lock()
        try {
            load(
                accountStableId = accountStableId,
                username = username,
                after = null,
            )
        } finally {
            loadMutex.unlock()
        }
    }

    /**
     * SAVEDAUDIT01_A_GONE_CURSOR_DOES_NOT_END_THE_LIST_V1 (saved/history review 2026-12-01): the next
     * page is asked for after the last loaded item; if that item was unsaved (or unhidden, or its
     * vote removed) meanwhile, Reddit may answer with an empty last page and the rest of the list
     * never loaded. Before taking that as the end, the page after each of the three items before
     * it is asked for; the first that brings anything is used (the merge drops repeats).
     */
    private suspend fun pageAfterAGoneCursor(
        accessToken: String,
        username: String,
        queryKey: io.github.brealorg.subshell.data.RepositoryQueryKey,
        after: String,
    ): io.github.brealorg.subshell.data.network.NetworkPage<io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem>? {
        val earlier = (cacheStore.read(queryKey)?.items ?: return null)
            .map { it.fullname }
            .takeWhile { it != after }
            .takeLast(SAVED_HISTORY_GONE_CURSOR_TRIES)
            .reversed()
        for (cursor in earlier) {
            val retry = source(accessToken).saved(
                username = username,
                request = RepositoryPageRequest(
                    cursor = cursor,
                    limit = SAVED_HISTORY_PAGE_SIZE,
                    queryKey = queryKey,
                    operation = RepositoryLoadOperation.APPEND,
                ),
            )
            val page = (retry as? NetworkResult.Success)?.value ?: return null
            if (page.items.isNotEmpty() || page.nextCursor != null) return page
        }
        return null
    }

    override suspend fun append(
        accountStableId: String,
        username: String,
        after: String,
    ): AuthenticatedRedditSavedHistoryResult = withContext(ioDispatcher) {
        loadMutex.lock()
        try {
            load(
                accountStableId = accountStableId,
                username = username,
                after = after.trim().takeIf(String::isNotEmpty)
                    ?: return@withContext failed(
                        AuthenticatedRedditSavedHistoryFailureKind.PROTOCOL,
                    ),
            )
        } finally {
            loadMutex.unlock()
        }
    }

    override suspend fun readWholeListIfDue(
        accountStableId: String,
        username: String,
    ): Boolean = withContext(ioDispatcher) {
        val store = library ?: return@withContext false
        val (account, name) = normalizedIdentity(accountStableId, username) ?: return@withContext false
        if (!wholeListMutex.tryLock()) return@withContext false
        try {
            val startedAt = store.generation(account)
            // SAVEDLIBRARYREVIEW01_AN_ITEM_UNSAVED_DURING_A_READ_STAYS_OUT_V1
            val mark = store.readMark()
            val last = store.load(account).lastWalkEpochMillis
            val now = nowEpochMillis()
            if (last != null && now - last in 0 until SAVED_WHOLE_LIST_INTERVAL_MILLIS) return@withContext false
            val queryKey = redditMixedSavedHistoryQueryKey(accountStableId = account, username = name)
            val listed = mutableListOf<RedditSavedHistoryItem>()
            val asked = hashSetOf<String>()
            var after: String? = null
            do {
                // Asked again for each page: a long list can outlive the token it started with.
                val session = (capability.ensureAuthorized(account) as? AuthSessionResult.Authenticated)?.session
                    ?: return@withContext false
                val page = (
                    source(session.tokens.accessToken).saved(
                        username = name,
                        request = RepositoryPageRequest(
                            cursor = after,
                            limit = RedditListingNetworkDataSource.REDDIT_MAX_LISTING_LIMIT,
                            queryKey = queryKey,
                            operation = if (after == null) RepositoryLoadOperation.REFRESH else RepositoryLoadOperation.APPEND,
                        ),
                    ) as? NetworkResult.Success
                    )?.value ?: return@withContext false
                // SAVEDAUDIT01: the item a page was asked for after was unsaved meanwhile, and Reddit
                // answers with an empty last page. That is not the list's end.
                if (after != null && page.items.isEmpty()) return@withContext false
                // Searchable as it arrives; only the whole list may take anything away.
                val cameAfter = after
                store.change(account, startedAt) { library ->
                    val unsaved = store.unsavedSince(account, mark)
                    library.withPage(page.items.filterNot { it.fullname in unsaved }, cameAfter)
                } ?: return@withContext false
                listed += page.items
                after = page.nextCursor
                // A cursor given twice would never end; what was read is then not the whole list.
                if (after != null && !asked.add(after)) return@withContext false
            } while (after != null)
            val answers = askAbout(account, store.load(account).toAskAbout(listed).take(SAVED_MISSING_ITEMS_ASKED))
            store.change(account, startedAt) { library ->
                val unsaved = store.unsavedSince(account, mark)
                library.withWholeList(listed.filterNot { it.fullname in unsaved }, now, answers)
            } != null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            wholeListMutex.unlock()
        }
    }

    /** One small thread read each, in turn; the first that gets no answer ends it until the next whole read. */
    private suspend fun askAbout(account: String, entries: List<SavedLibraryEntry>): Map<String, SavedItemAnswer> {
        val answers = HashMap<String, SavedItemAnswer>()
        entries.forEach { entry ->
            val session = (capability.ensureAuthorized(account) as? AuthSessionResult.Authenticated)?.session ?: return answers
            val (postId, comment) = when (val item = entry.item) {
                is RedditSavedHistoryItem.PostItem -> item.post.id to null
                is RedditSavedHistoryItem.CommentItem -> item.comment.postId to entry.fullname
            }
            answers[entry.fullname] = httpClient(session.tokens.accessToken).readSavedItemAnswer(postId, comment) ?: return answers
        }
        return answers
    }

    private suspend fun load(
        accountStableId: String,
        username: String,
        after: String?,
    ): AuthenticatedRedditSavedHistoryResult {
        val identity = normalizedIdentity(accountStableId, username)
            ?: return failed(
                AuthenticatedRedditSavedHistoryFailureKind.PROTOCOL,
            )
        val account = identity.first
        val normalizedUsername = identity.second
        val queryKey = redditMixedSavedHistoryQueryKey(
            accountStableId = account,
            username = normalizedUsername,
        )

        val session = when (val authResult = capability.ensureAuthorized(account)) {
            is AuthSessionResult.Authenticated -> authResult.session
            AuthSessionResult.ReauthenticationRequired ->
                return AuthenticatedRedditSavedHistoryResult.AuthorizationRequired
            is AuthSessionResult.EndpointFailure ->
                return failed(
                    kind = AuthenticatedRedditSavedHistoryFailureKind.SESSION,
                    retryable = authResult.result.savedHistoryRetryable(),
                    details = authResult.result.toFailureDetails(),
                )
            AuthSessionResult.StorageFailure ->
                return failed(
                    kind = AuthenticatedRedditSavedHistoryFailureKind.STORAGE,
                    retryable = true,
                )
            AuthSessionResult.NoPendingCallback,
            AuthSessionResult.ClientConfigurationMismatch,
            is AuthSessionResult.AuthorizationDenied,
            -> return failed(
                AuthenticatedRedditSavedHistoryFailureKind.SESSION,
            )
        }

        val libraryGeneration = library?.generation(account)
        val libraryMark = library?.readMark()
        val operation = if (after == null) {
            RepositoryLoadOperation.REFRESH
        } else {
            RepositoryLoadOperation.APPEND
        }
        val result = source(session.tokens.accessToken).saved(
            username = normalizedUsername,
            request = RepositoryPageRequest(
                cursor = after,
                limit = SAVED_HISTORY_PAGE_SIZE,
                queryKey = queryKey,
                operation = operation,
            ),
        )

        return when (result) {
            is NetworkResult.Success -> {
                var pageItems = result.value.items
                val stored = try {
                    if (after == null) {
                        cacheStore.refresh(
                            queryKey = queryKey,
                            items = result.value.items,
                            nextCursor = result.value.nextCursor,
                        )
                    } else {
                        val page = if (result.value.items.isEmpty() && result.value.nextCursor == null) {
                            pageAfterAGoneCursor(session.tokens.accessToken, normalizedUsername, queryKey, after)
                                ?: result.value
                        } else {
                            result.value
                        }
                        pageItems = page.items
                        cacheStore.append(
                            queryKey = queryKey,
                            expectedCursor = after,
                            items = page.items,
                            nextCursor = page.nextCursor,
                        )
                    }
                } catch (_: SavedHistoryAppendNeedsRefreshException) {
                    // OCB-618: nothing cached to continue; reload from the top.
                    return load(accountStableId, username, after = null)
                } catch (_: IllegalArgumentException) {
                    return failed(
                        AuthenticatedRedditSavedHistoryFailureKind.PROTOCOL,
                    )
                } catch (_: IllegalStateException) {
                    return failed(
                        AuthenticatedRedditSavedHistoryFailureKind.PROTOCOL,
                    )
                } catch (_: Exception) {
                    return failed(
                        kind = AuthenticatedRedditSavedHistoryFailureKind.STORAGE,
                        retryable = true,
                    )
                }
                // The list is shown whether or not the library could take the page.
                bestEffort {
                    library?.change(account, libraryGeneration) { known ->
                        val unsaved = libraryMark?.let { library.unsavedSince(account, it) }.orEmpty()
                        known.withPage(pageItems.filterNot { it.fullname in unsaved }, after)
                    }
                }
                AuthenticatedRedditSavedHistoryResult.Loaded(
                    snapshot = AuthenticatedRedditSavedHistorySnapshot(
                        items = stored.items,
                        nextCursor = stored.nextCursor,
                    ),
                    fromCache = false,
                )
            }
            is NetworkResult.HttpFailure ->
                failed(
                    kind = AuthenticatedRedditSavedHistoryFailureKind.HTTP,
                    retryable = result.retryable,
                    details = result.failureDetailsOrNull(),
                )
            is NetworkResult.TransportFailure ->
                failed(
                    kind = AuthenticatedRedditSavedHistoryFailureKind.TRANSPORT,
                    retryable = result.retryable,
                    details = result.failureDetailsOrNull(),
                )
            is NetworkResult.ProtocolFailure ->
                failed(
                    kind = AuthenticatedRedditSavedHistoryFailureKind.PROTOCOL,
                    details = result.failureDetailsOrNull(),
                )
        }
    }

    private fun source(
        accessToken: String,
    ): RedditAccountHistoryNetworkDataSource =
        RedditAccountHistoryNetworkDataSource(httpClient(accessToken))

    private fun httpClient(accessToken: String): SubshellHttpClient =
        SubshellHttpClient(
            callFactory = callFactory,
            endpoint = endpoint,
            json = SubshellNetworkJson.providerJson,
            userAgent = userAgent,
            bearerTokenProvider = capability.bearerTokenProvider(accessToken),
        )

    private fun normalizedIdentity(
        accountStableId: String,
        username: String,
    ): Pair<String, String>? {
        val account = accountStableId.trim().takeIf(String::isNotEmpty)
            ?: return null
        val normalizedUsername = runCatching {
            normalizeRedditUsername(username)
        }.getOrNull() ?: return null
        return account to normalizedUsername
    }

    private fun failed(
        kind: AuthenticatedRedditSavedHistoryFailureKind,
        retryable: Boolean = false,
        details: FailureDetails? = null,
    ): AuthenticatedRedditSavedHistoryResult.Failed =
        AuthenticatedRedditSavedHistoryResult.Failed(
            kind = kind,
            retryable = retryable,
            details = details ?: if (
                kind == AuthenticatedRedditSavedHistoryFailureKind.STORAGE
            ) {
                FailureDetails(
                    retryable = retryable,
                    localKind = LocalFailureKind.STORAGE,
                )
            } else {
                null
            },
        )
}

private fun OAuthEndpointResult<*>.savedHistoryRetryable(): Boolean = when (this) {
    is OAuthEndpointResult.HttpFailure -> retryable
    is OAuthEndpointResult.TransportFailure -> retryable
    is OAuthEndpointResult.ProtocolFailure -> false
    is OAuthEndpointResult.Success -> false
}

internal const val SAVED_HISTORY_PAGE_SIZE = 25

internal const val SAVED_WHOLE_LIST_INTERVAL_MILLIS = 24L * 60 * 60 * 1_000

/** Requests one whole read may spend on items Reddit's list left out; the rest wait for the next. */
internal const val SAVED_MISSING_ITEMS_ASKED = 50

private const val SAVED_HISTORY_GONE_CURSOR_TRIES = 3
