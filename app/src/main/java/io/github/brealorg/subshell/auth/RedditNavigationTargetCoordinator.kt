package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.error.LocalFailureKind
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.RedditAccountHistoryKind
import io.github.brealorg.subshell.data.account.CommentTargetLookup
import io.github.brealorg.subshell.data.account.RedditAccountHistoryUiFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditAccountHistoryCommentLoader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxLoader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxTargetResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditProfileCommentTargetResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditProfileCommentsFailureKind
import io.github.brealorg.subshell.data.normalizeRedditUsername
import io.github.brealorg.subshell.model.Post
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * #215: the Reddit navigation target resolvers moved out of
 * AuthConnectViewModel — the post behind an inbox or deep-link target, and
 * the post behind a comment in the open profile or saved history. A history
 * answer is dropped when that history changed during the read.
 */
internal class RedditNavigationTargetCoordinator(
    private val scope: CoroutineScope,
    private val inboxLoader: AuthenticatedRedditInboxLoader?,
    private val commentLoader: AuthenticatedRedditAccountHistoryCommentLoader?,
    private val redditAccountHistoryCoordinator: RedditAccountHistoryRequestCoordinator,
    private val redditSavedHistoryCoordinator: RedditSavedHistoryRequestCoordinator,
    // DIAG05_TARGET_LOOKUP_FAILURE_IS_RECORDED_V1
    private val recordLookupFailure: (scopeKey: String, details: FailureDetails?) -> Unit = { _, _ -> },
) {
    fun resolveRedditNavigationTargetPost(
        accountStableId: String,
        postId: String,
        onResolved: (Post?) -> Unit,
    ) {
        val account = accountStableId.trim()
        val targetPostId = postId.trim().removePrefix("t3_")
        if (account.isEmpty() || targetPostId.isEmpty()) {
            onResolved(null)
            return
        }
        val loader = inboxLoader
        if (loader == null) {
            onResolved(null)
            return
        }
        scope.launch {
            val result = try {
                loader.resolveTargetPost(account, targetPostId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AuthenticatedRedditInboxTargetResult.Failed(
                    kind = AuthenticatedRedditInboxFailureKind.STORAGE,
                    retryable = true,
                    details = FailureDetails(retryable = true, localKind = LocalFailureKind.UNKNOWN)
                        .withExceptionClass(error),
                )
            }
            when (result) {
                is AuthenticatedRedditInboxTargetResult.Loaded ->
                    onResolved(result.post)
                AuthenticatedRedditInboxTargetResult.AuthorizationRequired,
                AuthenticatedRedditInboxTargetResult.NotFound,
                -> onResolved(null)
                is AuthenticatedRedditInboxTargetResult.Failed -> {
                    recordLookupFailure("link_target_post", result.details)
                    onResolved(null)
                }
            }
        }
    }

    fun resolveRedditProfileCommentTarget(
        accountStableId: String,
        username: String,
        postId: String,
        onResolved: (CommentTargetLookup) -> Unit,
    ) = resolveHistoryCommentTarget(
        accountStableId = accountStableId,
        username = username,
        postId = postId,
        onResolved = onResolved,
        historyMatches = { account, normalizedUsername ->
            redditAccountHistoryCoordinator.uiState.value.matches(
                accountStableId = account,
                username = normalizedUsername,
                kind = RedditAccountHistoryKind.COMMENTS,
            )
        },
        markHistory = { account, normalizedUsername, authorizationRequired, failureKind, failureRetryable, failureDetails ->
            redditAccountHistoryCoordinator.updateAuthorizationState(
                accountStableId = account,
                username = normalizedUsername,
                authorizing = false,
                authorizationRequired = authorizationRequired,
                failureKind = failureKind,
                failureRetryable = failureRetryable,
                failureDetails = failureDetails,
            )
        },
    )

    fun resolveRedditSavedCommentTarget(
        accountStableId: String,
        username: String,
        postId: String,
        onResolved: (CommentTargetLookup) -> Unit,
    ) = resolveHistoryCommentTarget(
        accountStableId = accountStableId,
        username = username,
        postId = postId,
        onResolved = onResolved,
        historyMatches = { account, normalizedUsername ->
            redditSavedHistoryCoordinator.uiState.value.matches(
                accountStableId = account,
                username = normalizedUsername,
            )
        },
        markHistory = { account, normalizedUsername, authorizationRequired, failureKind, failureRetryable, failureDetails ->
            redditSavedHistoryCoordinator.updateAuthorizationState(
                accountStableId = account,
                username = normalizedUsername,
                authorizing = false,
                authorizationRequired = authorizationRequired,
                failureKind = failureKind,
                failureRetryable = failureRetryable,
                failureDetails = failureDetails,
            )
        },
    )

    /**
     * The post behind a comment in the open profile or saved history. The
     * answer is dropped when [historyMatches] no longer holds after the read;
     * an authorization need or a failure is written back through [markHistory].
     */
    private fun resolveHistoryCommentTarget(
        accountStableId: String,
        username: String,
        postId: String,
        onResolved: (CommentTargetLookup) -> Unit,
        historyMatches: (account: String, normalizedUsername: String) -> Boolean,
        markHistory: (
            account: String,
            normalizedUsername: String,
            authorizationRequired: Boolean,
            failureKind: RedditAccountHistoryUiFailureKind?,
            failureRetryable: Boolean,
            failureDetails: FailureDetails?,
        ) -> Unit,
    ) {
        val account = accountStableId.trim()
        val normalizedUsername = runCatching {
            normalizeRedditUsername(username)
        }.getOrNull()
        val normalizedPostId = postId
            .trim()
            .removePrefix("t3_")
            .takeIf(String::isNotEmpty)

        if (
            account.isEmpty() ||
            normalizedUsername == null ||
            normalizedPostId == null
        ) {
            // REFINE05_A_TAP_THAT_CANNOT_BE_READ_STILL_SAYS_SO_V1 (review 2026-12-22): no read, no
            // history notice; the tap says the post cannot be opened, as F1 did.
            onResolved(CommentTargetLookup.NotFound)
            return
        }

        // Review 2026-12-22: no loader, or a history that has moved on (another account or profile),
        // has nothing to say, before the read as after it.
        val loader = commentLoader
        if (
            loader == null ||
            !historyMatches(account, normalizedUsername)
        ) {
            onResolved(CommentTargetLookup.Failed)
            return
        }

        scope.launch {
            val result = try {
                loader.resolveTargetPost(
                    accountStableId = account,
                    postId = normalizedPostId,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                AuthenticatedRedditProfileCommentTargetResult.Failed(
                    kind = AuthenticatedRedditProfileCommentsFailureKind.STORAGE,
                    retryable = true,
                )
            }

            if (!historyMatches(account, normalizedUsername)) {
                onResolved(CommentTargetLookup.Failed)
                return@launch
            }

            when (result) {
                is AuthenticatedRedditProfileCommentTargetResult.Loaded ->
                    onResolved(CommentTargetLookup.Found(result.post))

                AuthenticatedRedditProfileCommentTargetResult.AuthorizationRequired -> {
                    markHistory(account, normalizedUsername, true, null, false, null)
                    onResolved(CommentTargetLookup.Failed)
                }

                AuthenticatedRedditProfileCommentTargetResult.NotFound ->
                    onResolved(CommentTargetLookup.NotFound)

                is AuthenticatedRedditProfileCommentTargetResult.Failed -> {
                    markHistory(
                        account,
                        normalizedUsername,
                        false,
                        result.kind.toAccountHistoryUiFailureKind(),
                        result.retryable,
                        result.details,
                    )
                    onResolved(CommentTargetLookup.Failed)
                }
            }
        }
    }
}

private fun AuthenticatedRedditProfileCommentsFailureKind
    .toAccountHistoryUiFailureKind(): RedditAccountHistoryUiFailureKind =
    when (this) {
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
