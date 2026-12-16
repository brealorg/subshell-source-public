package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.RedditAccountHistoryKind
import io.github.brealorg.subshell.data.RedditProfilePostsOrder
import io.github.brealorg.subshell.data.RepositoryLoadOperation
import io.github.brealorg.subshell.data.RepositoryQueryKey
import io.github.brealorg.subshell.data.account.RedditAccountHistoryUiFailureKind
import io.github.brealorg.subshell.data.account.refreshReplacesAppend
import io.github.brealorg.subshell.data.account.RedditAccountHistoryUiState
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditAccountHistoryCommentLoader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditAccountHistoryFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditAccountHistoryUpdateResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditAccountHistoryUpdater
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditProfileCommentsFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditProfileCommentsResult
import io.github.brealorg.subshell.data.normalizeRedditUsername
import io.github.brealorg.subshell.data.redditAccountHistoryQueryKey
import io.github.brealorg.subshell.model.ProfileCommentFixture
import io.github.brealorg.subshell.model.reannotateRedditMedia
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class RedditAccountHistoryRequestCoordinator(
    private val scope: CoroutineScope,
    private val updater: AuthenticatedRedditAccountHistoryUpdater?,
    private val commentLoader: AuthenticatedRedditAccountHistoryCommentLoader? = null,
    initialState: RedditAccountHistoryUiState = RedditAccountHistoryUiState(),
) {
    private val mutableUiState = MutableStateFlow(initialState)
    private var activeJob: Job? = null
    // SAVEDAUDIT01_ANOTHER_TAB_LETS_A_HISTORY_LOAD_FINISH_V1 (saved/history review 2026-12-01): one
    // coordinator serves every history tab; a tab change cancelled the other tab's load, and that
    // tab asks for its automatic refresh only once, so it stayed empty or stale. A post-history
    // load writes Room, which its tab reads, so it is left to finish for the same account.
    private var activeJobKind: RedditAccountHistoryKind? = null
    private var activeJobUser: Pair<String, String>? = null
    private val finishingPostJobs = java.util.Collections.synchronizedSet(mutableSetOf<Job>())
    private var latestRequestId = 0L

    val uiState: StateFlow<RedditAccountHistoryUiState> = mutableUiState.asStateFlow()

    // PROFILESSOT01_HISTORY_FOLLOWS_ITS_CACHE_V1 (#244): the stored comment
    // history is the source of truth (Google's offline-first pattern, as
    // INBOXSSOT01/COMMENTSSOT01); the Comments tab follows the history of the
    // account, user and kind last loaded, so an edit or delete written to the
    // store is what the tab shows.
    private var followedHistory: Pair<Triple<String, String, RedditAccountHistoryKind>, RedditProfilePostsOrder>? = null
    private var followStoredHistoryJob: Job? = null

    private fun followStoredHistory(
        loader: AuthenticatedRedditAccountHistoryCommentLoader,
        accountStableId: String,
        username: String,
        kind: RedditAccountHistoryKind,
        order: RedditProfilePostsOrder,
    ) {
        val history = Triple(accountStableId, username, kind) to order
        if (followedHistory == history && followStoredHistoryJob?.isActive == true) return
        followStoredHistoryJob?.cancel()
        followedHistory = history
        followStoredHistoryJob = scope.launch {
            try {
                loader.observeStoredHistory(accountStableId, username, kind, order).collect { stored ->
                    val current = mutableUiState.value
                    // Empty is a history not stored (or evicted), never a
                    // reason to blank the tab.
                    if (
                        stored.isEmpty() ||
                        !current.matches(accountStableId, username, kind) ||
                        current.order != order
                    ) return@collect
                    if (current.comments == stored) return@collect
                    mutableUiState.value = current.copy(
                        comments = stored,
                        loaded = true,
                        contentRevision = current.contentRevision + 1L,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                followedHistory = null
            }
        }
    }

    /**
     * PROFILESSOT01_HISTORY_KEEPS_EDITS_AND_DELETES_V1: a confirmed comment
     * edit reaches every stored history that lists the comment; it only
     * changed the thread, so the Comments tab kept the old text.
     */
    fun applyEditedComment(commentFullname: String, text: String) {
        updateStoredHistoryComment(commentFullname) { stored ->
            stored.copy(body = reannotateRedditMedia(text.trim(), previous = stored.body))
        }
    }

    /** A confirmed delete leaves the comment out of the stored histories, as Reddit does. */
    fun applyDeletedComment(commentFullname: String) {
        updateStoredHistoryComment(commentFullname) { null }
    }

    private fun updateStoredHistoryComment(
        commentFullname: String,
        transform: (ProfileCommentFixture) -> ProfileCommentFixture?,
    ) {
        val loader = commentLoader ?: return
        scope.launch {
            try {
                loader.updateStoredHistoryComment(commentFullname, transform)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The next read of the history rebinds it.
            }
        }
    }

    fun update(
        accountStableId: String,
        username: String,
        kind: RedditAccountHistoryKind,
        operation: RepositoryLoadOperation,
        order: RedditProfilePostsOrder = RedditProfilePostsOrder.DEFAULT,
    ) {
        // Only a comment history is read in another order (the Comments tab).
        val order = if (kind.isPostHistory) RedditProfilePostsOrder.DEFAULT else order
        val account = accountStableId.trim()
        val normalizedUsername = runCatching { normalizeRedditUsername(username) }.getOrNull()
        if (
            account.isEmpty() ||
            normalizedUsername == null ||
            operation !in setOf(
                RepositoryLoadOperation.REFRESH,
                RepositoryLoadOperation.APPEND,
            )
        ) {
            activeJob?.cancel()
            mutableUiState.value = RedditAccountHistoryUiState(
                failureKind = RedditAccountHistoryUiFailureKind.CLIENT_CONFIGURATION,
            )
            return
        }

        val queryKey = runCatching {
            redditAccountHistoryQueryKey(
                accountStableId = account,
                username = normalizedUsername,
                kind = kind,
                order = order,
            )
        }.getOrNull()

        if (queryKey == null) {
            activeJob?.cancel()
            mutableUiState.value = RedditAccountHistoryUiState(
                failureKind = RedditAccountHistoryUiFailureKind.CLIENT_CONFIGURATION,
            )
            return
        }

        val current = mutableUiState.value
        val sameList = current.matches(account, normalizedUsername, kind) && current.order == order
        if (
            sameList &&
            current.inProgress &&
            !refreshReplacesAppend(operation, current.inProgressOperation)
        ) {
            return
        }

        if (
            !kind.isPostHistory &&
            operation == RepositoryLoadOperation.APPEND &&
            (
                !sameList ||
                    current.nextCursor.isNullOrBlank()
            )
        ) {
            return
        }

        val retained = current.takeIf { sameList }
        val requestId = nextRequestId()
        releaseOrCancelActiveJob(account, normalizedUsername, kind)
        mutableUiState.value = RedditAccountHistoryUiState(
            accountStableId = account,
            username = normalizedUsername,
            kind = kind,
            queryKey = queryKey,
            order = order,
            comments = retained?.comments.orEmpty(),
            nextCursor = retained?.nextCursor,
            fromCache = retained?.fromCache == true,
            loaded = retained?.loaded == true,
            inProgressOperation = operation,
            failureDetails = null,
            contentRevision = retained?.contentRevision ?: 0L,
        )

        if (kind.isPostHistory) {
            startPostRequest(
                requestId = requestId,
                accountStableId = account,
                username = normalizedUsername,
                kind = kind,
                queryKey = queryKey,
                operation = operation,
            )
        } else {
            startCommentRequest(
                requestId = requestId,
                accountStableId = account,
                username = normalizedUsername,
                kind = kind,
                queryKey = queryKey,
                operation = operation,
                appendCursor = retained?.nextCursor,
                order = order,
            )
        }
    }

    fun updateAuthorizationState(
        accountStableId: String,
        username: String,
        authorizing: Boolean,
        authorizationRequired: Boolean,
        failureKind: RedditAccountHistoryUiFailureKind? = null,
        failureRetryable: Boolean = false,
        failureDetails: FailureDetails? = null,
    ) {
        val current = mutableUiState.value
        if (!current.matchesUser(accountStableId, username)) return
        mutableUiState.value = current.copy(
            authorizing = authorizing,
            authorizationRequired = authorizationRequired,
            failureKind = failureKind,
            failureRetryable = failureRetryable,
            failureDetails = failureDetails,
        )
    }

    fun refreshAfterAuthorization(
        accountStableId: String,
        username: String,
    ) {
        val current = mutableUiState.value
        val kind = current.kind ?: return
        if (!current.matchesUser(accountStableId, username)) return
        update(
            accountStableId = accountStableId,
            username = username,
            kind = kind,
            operation = RepositoryLoadOperation.REFRESH,
            order = current.order,
        )
    }

    private fun releaseOrCancelActiveJob(account: String, username: String, kind: RedditAccountHistoryKind) {
        val job = activeJob ?: return
        val otherPostTab = activeJobKind?.isPostHistory == true && activeJobKind != kind &&
            activeJobUser == (account to username)
        if (otherPostTab && job.isActive) {
            finishingPostJobs += job
            job.invokeOnCompletion { finishingPostJobs -= job }
        } else {
            job.cancel()
        }
        activeJob = null
    }

    fun cancelPending() {
        nextRequestId()
        activeJob?.cancel()
        activeJob = null
        finishingPostJobs.toList().forEach(Job::cancel)
        followStoredHistoryJob?.cancel()
        followedHistory = null
    }

    private fun startPostRequest(
        requestId: Long,
        accountStableId: String,
        username: String,
        kind: RedditAccountHistoryKind,
        queryKey: RepositoryQueryKey,
        operation: RepositoryLoadOperation,
    ) {
        val resolvedUpdater = updater
        if (resolvedUpdater == null) {
            mutableUiState.value = mutableUiState.value.copy(
                inProgressOperation = null,
                failedOperation = operation,
                failureKind = RedditAccountHistoryUiFailureKind.CLIENT_CONFIGURATION,
            )
            return
        }

        activeJobKind = kind
        activeJobUser = accountStableId to username
        activeJob = scope.launch {
            val result = try {
                resolvedUpdater.synchronize(
                    accountStableId = accountStableId,
                    username = username,
                    kind = kind,
                    operation = operation,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AuthenticatedRedditAccountHistoryUpdateResult.Failed(
                    kind = AuthenticatedRedditAccountHistoryFailureKind.STORAGE,
                    retryable = true,
                )
            }
            if (!isCurrent(requestId, accountStableId, username, kind, queryKey)) {
                return@launch
            }

            mutableUiState.value = when (result) {
                is AuthenticatedRedditAccountHistoryUpdateResult.Applied ->
                    mutableUiState.value.copy(
                        inProgressOperation = null,
                        failedOperation = null,
                        failureKind = null,
                        failureRetryable = false,
                        failureDetails = null,
                        authorizing = false,
                        authorizationRequired = false,
                        contentRevision = mutableUiState.value.contentRevision + 1L,
                    )
                AuthenticatedRedditAccountHistoryUpdateResult.AuthorizationRequired ->
                    mutableUiState.value.copy(
                        inProgressOperation = null,
                        failedOperation = operation,
                        authorizing = false,
                        authorizationRequired = true,
                        failureKind = null,
                        failureRetryable = false,
                        failureDetails = null,
                    )
                is AuthenticatedRedditAccountHistoryUpdateResult.Failed ->
                    mutableUiState.value.copy(
                        inProgressOperation = null,
                        failedOperation = operation,
                        failureKind = result.kind.toUiFailureKind(),
                        failureRetryable = result.retryable,
                        failureDetails = result.details,
                    )
            }
        }
    }

    private fun startCommentRequest(
        requestId: Long,
        accountStableId: String,
        username: String,
        kind: RedditAccountHistoryKind,
        queryKey: RepositoryQueryKey,
        operation: RepositoryLoadOperation,
        appendCursor: String?,
        order: RedditProfilePostsOrder,
    ) {
        val resolvedLoader = commentLoader
        if (resolvedLoader == null) {
            mutableUiState.value = mutableUiState.value.copy(
                inProgressOperation = null,
                failedOperation = operation,
                failureKind = RedditAccountHistoryUiFailureKind.CLIENT_CONFIGURATION,
            )
            return
        }

        followStoredHistory(resolvedLoader, accountStableId, username, kind, order)
        activeJobKind = kind
        activeJobUser = accountStableId to username
        activeJob = scope.launch {
            if (
                operation == RepositoryLoadOperation.REFRESH &&
                mutableUiState.value.comments.isEmpty()
            ) {
                val cached = try {
                    resolvedLoader.cached(
                        accountStableId = accountStableId,
                        username = username,
                        kind = kind,
                        order = order,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    AuthenticatedRedditProfileCommentsResult.Failed(
                        kind = AuthenticatedRedditProfileCommentsFailureKind.STORAGE,
                        retryable = true,
                    )
                }
                if (!isCurrent(requestId, accountStableId, username, kind, queryKey)) {
                    return@launch
                }
                if (cached is AuthenticatedRedditProfileCommentsResult.Loaded) {
                    val latest = mutableUiState.value
                    mutableUiState.value = latest.copy(
                        comments = cached.snapshot.comments,
                        nextCursor = cached.snapshot.nextCursor,
                        fromCache = true,
                        loaded = true,
                        failureKind = null,
                        failureRetryable = false,
                        failureDetails = null,
                        contentRevision = latest.contentRevision + 1L,
                    )
                }
            }

            val result = try {
                if (operation == RepositoryLoadOperation.APPEND) {
                    resolvedLoader.append(
                        accountStableId = accountStableId,
                        username = username,
                        kind = kind,
                        after = requireNotNull(appendCursor),
                        order = order,
                    )
                } else {
                    resolvedLoader.synchronize(
                        accountStableId = accountStableId,
                        username = username,
                        kind = kind,
                        order = order,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AuthenticatedRedditProfileCommentsResult.Failed(
                    kind = AuthenticatedRedditProfileCommentsFailureKind.STORAGE,
                    retryable = true,
                )
            }
            if (!isCurrent(requestId, accountStableId, username, kind, queryKey)) {
                return@launch
            }

            val current = mutableUiState.value
            mutableUiState.value = when (result) {
                is AuthenticatedRedditProfileCommentsResult.Loaded ->
                    current.copy(
                        comments = result.snapshot.comments,
                        nextCursor = result.snapshot.nextCursor,
                        fromCache = result.fromCache,
                        loaded = true,
                        inProgressOperation = null,
                        failedOperation = null,
                        failureKind = null,
                        failureRetryable = false,
                        failureDetails = null,
                        authorizing = false,
                        authorizationRequired = false,
                        contentRevision = current.contentRevision + 1L,
                    )
                AuthenticatedRedditProfileCommentsResult.AuthorizationRequired ->
                    current.copy(
                        inProgressOperation = null,
                        failedOperation = operation,
                        authorizing = false,
                        authorizationRequired = true,
                        failureKind = null,
                        failureRetryable = false,
                        failureDetails = null,
                        contentRevision = current.contentRevision + 1L,
                    )
                AuthenticatedRedditProfileCommentsResult.NotCached ->
                    current.copy(
                        inProgressOperation = null,
                        failedOperation = operation,
                        failureKind = RedditAccountHistoryUiFailureKind.STORAGE,
                        failureRetryable = true,
                        failureDetails = null,
                        contentRevision = current.contentRevision + 1L,
                    )
                is AuthenticatedRedditProfileCommentsResult.Failed ->
                    current.copy(
                        inProgressOperation = null,
                        failedOperation = operation,
                        failureKind = result.kind.toUiFailureKind(),
                        failureRetryable = result.retryable,
                        failureDetails = result.details,
                        contentRevision = current.contentRevision + 1L,
                    )
            }
        }
    }

    private fun isCurrent(
        requestId: Long,
        accountStableId: String,
        username: String,
        kind: RedditAccountHistoryKind,
        queryKey: RepositoryQueryKey,
    ): Boolean =
        requestId == latestRequestId &&
            mutableUiState.value.matches(accountStableId, username, kind) &&
            mutableUiState.value.queryKey == queryKey

    private fun nextRequestId(): Long {
        check(latestRequestId < Long.MAX_VALUE) {
            "Reddit account history request identity exhausted"
        }
        latestRequestId += 1L
        return latestRequestId
    }
}

private fun AuthenticatedRedditAccountHistoryFailureKind.toUiFailureKind():
    RedditAccountHistoryUiFailureKind = when (this) {
        AuthenticatedRedditAccountHistoryFailureKind.CLIENT_CONFIGURATION ->
            RedditAccountHistoryUiFailureKind.CLIENT_CONFIGURATION
        AuthenticatedRedditAccountHistoryFailureKind.SESSION ->
            RedditAccountHistoryUiFailureKind.SESSION
        AuthenticatedRedditAccountHistoryFailureKind.HTTP ->
            RedditAccountHistoryUiFailureKind.HTTP
        AuthenticatedRedditAccountHistoryFailureKind.TRANSPORT ->
            RedditAccountHistoryUiFailureKind.TRANSPORT
        AuthenticatedRedditAccountHistoryFailureKind.PROTOCOL ->
            RedditAccountHistoryUiFailureKind.PROTOCOL
        AuthenticatedRedditAccountHistoryFailureKind.STORAGE ->
            RedditAccountHistoryUiFailureKind.STORAGE
        AuthenticatedRedditAccountHistoryFailureKind.END_REACHED ->
            RedditAccountHistoryUiFailureKind.END_REACHED
    }

private fun AuthenticatedRedditProfileCommentsFailureKind.toUiFailureKind():
    RedditAccountHistoryUiFailureKind = when (this) {
        AuthenticatedRedditProfileCommentsFailureKind.SESSION ->
            RedditAccountHistoryUiFailureKind.SESSION
        AuthenticatedRedditProfileCommentsFailureKind.HTTP ->
            RedditAccountHistoryUiFailureKind.HTTP
        AuthenticatedRedditProfileCommentsFailureKind.TRANSPORT ->
            RedditAccountHistoryUiFailureKind.TRANSPORT
        AuthenticatedRedditProfileCommentsFailureKind.PROTOCOL ->
            RedditAccountHistoryUiFailureKind.PROTOCOL
        AuthenticatedRedditProfileCommentsFailureKind.STORAGE ->
            RedditAccountHistoryUiFailureKind.STORAGE
    }
