package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.account.AccountSessionDirectory
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.OwnContentType
import io.github.brealorg.subshell.data.account.PostManageFailureKind
import io.github.brealorg.subshell.data.account.PostManageMutationRequest
import io.github.brealorg.subshell.data.account.PostManageOperation
import io.github.brealorg.subshell.data.account.PostManagePhase
import io.github.brealorg.subshell.data.account.PostManageSnapshot
import io.github.brealorg.subshell.data.account.PostManageTarget
import io.github.brealorg.subshell.data.account.PostManageUiState
import io.github.brealorg.subshell.data.account.applyPostManageMutation
import io.github.brealorg.subshell.data.account.ownContentActions
import io.github.brealorg.subshell.data.auth.AuthBrowserLaunchResult
import io.github.brealorg.subshell.data.auth.AuthCommentWriteCapability
import io.github.brealorg.subshell.data.auth.AuthCommentWriteCapabilityFailureKind
import io.github.brealorg.subshell.data.auth.AuthCommentWriteCapabilityResult
import io.github.brealorg.subshell.data.auth.OAuthClientMode
import io.github.brealorg.subshell.data.auth.PostManageAuthorizationContext
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManageFailureKind
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManageLoadResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManageMutationResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManager
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.error.LocalFailureKind
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import io.github.brealorg.subshell.data.auth.AUTH_CALLBACK_CANCELLED_TOKEN

internal class PostManageCoordinator(
    private val manager: AuthenticatedPostManager?,
    private val accountDirectory: AccountSessionDirectory?,
    private val editCapability: AuthCommentWriteCapability?,
    private val editClientMode: OAuthClientMode?,
    private val flairCapability: AuthCommentWriteCapability?,
    private val flairClientMode: OAuthClientMode?,
    private val moderationCapability: AuthCommentWriteCapability?,
    private val moderationClientMode: OAuthClientMode?,
) {
    private val operationMutex = Mutex()
    private val mutableUiState = MutableStateFlow(PostManageUiState())
    private var pendingMutation: PostManageMutationRequest? = null
    private var completionRevision = 0L

    val uiState: StateFlow<PostManageUiState> = mutableUiState.asStateFlow()

    suspend fun load(target: PostManageTarget) {
        // LOW9_LOAD_KEEPS_A_CHANGE_WAITING_FOR_AUTHORIZATION_V1 (OCB-435): the
        // sheet calls load() each time it opens; a change for this post that
        // waits for authorization is kept so the callback still sends it.
        val waiting = mutableUiState.value
        if (
            pendingMutation != null &&
            waiting.target == target &&
            waiting.phase in setOf(
                PostManagePhase.AUTHORIZATION_REQUIRED,
                PostManagePhase.AUTHORIZING,
                PostManagePhase.AWAITING_CALLBACK,
            )
        ) {
            return
        }
        if (!operationMutex.tryLock()) return
        try {
            pendingMutation = null
            val account = activeAuthenticatedAccount(target.accountStableId)
            if (account == null) {
                mutableUiState.value =
                    failure(target, PostManageFailureKind.ACCOUNT_CHANGED)
                return
            }
            if (!target.asModerator && !isOwner(account.username, target.postAuthor)) {
                mutableUiState.value =
                    failure(target, PostManageFailureKind.NOT_OWNER)
                return
            }
            val configuredManager = manager ?: run {
                mutableUiState.value =
                    failure(target, PostManageFailureKind.CONFIGURATION)
                return
            }
            mutableUiState.value = PostManageUiState(
                phase = PostManagePhase.LOADING,
                target = target,
                completionRevision = completionRevision,
            )
            val result = try {
                configuredManager.load(target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AuthenticatedPostManageLoadResult.Failed(
                    kind = AuthenticatedPostManageFailureKind.TRANSPORT,
                    retryable = true,
                    failureDetails = FailureDetails(
                        retryable = true,
                        localKind = LocalFailureKind.UNKNOWN,
                    ).withExceptionClass(error),
                )
            }
            when (result) {
                is AuthenticatedPostManageLoadResult.Loaded -> {
                    if (!target.asModerator && !isOwner(account.username, result.snapshot.author)) {
                        mutableUiState.value =
                            failure(target, PostManageFailureKind.NOT_OWNER)
                        return
                    }
                    mutableUiState.value = PostManageUiState(
                        phase = PostManagePhase.IDLE,
                        target = target,
                        snapshot = result.snapshot,
                        completionRevision = completionRevision,
                    )
                }
                is AuthenticatedPostManageLoadResult.Failed ->
                    mutableUiState.value = failure(
                        target = target,
                        kind = result.kind.toFailureKind(),
                        retryable = result.retryable,
                        retryAfterMs = result.retryAfterMs,
                        httpStatusCode = result.httpStatusCode,
                        failureDetails = result.failureDetails,
                    )
            }
        } finally {
            operationMutex.unlock()
        }
    }

    suspend fun mutate(request: PostManageMutationRequest) {
        if (!operationMutex.tryLock()) return
        try {
            pendingMutation = request
            val account = activeAuthenticatedAccount(request.target.accountStableId)
            if (account == null) {
                mutableUiState.value = failure(
                    target = request.target,
                    kind = PostManageFailureKind.ACCOUNT_CHANGED,
                    operation = request.operation,
                    snapshot = mutableUiState.value.snapshot,
                )
                return
            }
            // ISSUE295_MODERATOR_SETS_POST_FLAIR_V1: a moderator never changes the
            // author's reply notifications.
            val moderatorMayChange = request.target.asModerator &&
                request.operation != PostManageOperation.SET_SEND_REPLIES
            if (!moderatorMayChange && !isOwner(account.username, request.target.postAuthor)) {
                mutableUiState.value = failure(
                    target = request.target,
                    kind = PostManageFailureKind.NOT_OWNER,
                    operation = request.operation,
                    snapshot = mutableUiState.value.snapshot,
                )
                return
            }
            val configuredManager = manager ?: run {
                mutableUiState.value = failure(
                    target = request.target,
                    kind = PostManageFailureKind.CONFIGURATION,
                    operation = request.operation,
                    snapshot = mutableUiState.value.snapshot,
                )
                return
            }
            val previousSnapshot = mutableUiState.value.snapshot
            mutableUiState.value = PostManageUiState(
                phase = PostManagePhase.SENDING,
                target = request.target,
                operation = request.operation,
                snapshot = previousSnapshot,
                completionRevision = completionRevision,
            )
            val result = try {
                configuredManager.mutate(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                AuthenticatedPostManageMutationResult.Failed(
                    kind = AuthenticatedPostManageFailureKind.TRANSPORT,
                    retryable = false,
                    failureDetails = FailureDetails(
                        retryable = false,
                        localKind = LocalFailureKind.UNKNOWN,
                    ).withExceptionClass(error),
                )
            }
            when (result) {
                AuthenticatedPostManageMutationResult.Updated -> {
                    // POSTMANAGEREVIEW01_A_SAVED_CHANGE_SHOWS_WHAT_REDDIT_STORED_V1: one read after
                    // the write (nothing is sent again); Reddit's values are shown when they
                    // carry the change, else the local copy (a read that is not caught up yet).
                    val local = previousSnapshot?.let { snapshot -> applyPostManageMutation(snapshot, request) }
                    val stored = readBack(request)?.takeIf { current -> current.carries(request) }
                    completionRevision += 1L
                    pendingMutation = null
                    mutableUiState.value = PostManageUiState(
                        phase = PostManagePhase.SUCCEEDED,
                        target = request.target,
                        operation = request.operation,
                        snapshot = stored ?: local,
                        completionRevision = completionRevision,
                    )
                }
                is AuthenticatedPostManageMutationResult.Failed -> {
                    // LOW10_POST_MANAGE_LOST_ANSWER_IS_READ_BACK_V1 (OCB-436): the
                    // change may already be on Reddit; the post is loaded again
                    // (nothing is sent). If it shows the requested value the write
                    // counts as done, otherwise the sheet shows Reddit's values
                    // (the writes are absolute sets, so Retry is safe).
                    // POSTMANAGEREVIEW01_AN_UNCLEAR_ANSWER_IS_READ_BACK_V1: a 5xx, 408, 421 or 425
                    // may have been stored too, so it is read back like a lost answer.
                    if (
                        result.kind == AuthenticatedPostManageFailureKind.TRANSPORT ||
                        (result.kind == AuthenticatedPostManageFailureKind.HTTP && postManageOutcomeUnknown(result.httpStatusCode))
                    ) {
                        val current = readBack(request)
                        if (current != null) {
                            if (current.carries(request)) {
                                completionRevision += 1L
                                pendingMutation = null
                                mutableUiState.value = PostManageUiState(
                                    phase = PostManagePhase.SUCCEEDED,
                                    target = request.target,
                                    operation = request.operation,
                                    snapshot = current,
                                    completionRevision = completionRevision,
                                )
                            } else {
                                mutableUiState.value = failure(
                                    target = request.target,
                                    kind = result.kind.toFailureKind(),
                                    operation = request.operation,
                                    snapshot = current,
                                    retryable = true,
                                    httpStatusCode = result.httpStatusCode,
                                    failureDetails = result.failureDetails,
                                )
                            }
                            return
                        }
                    }
                    mutableUiState.value =
                        if (
                            result.kind ==
                            AuthenticatedPostManageFailureKind.AUTHORIZATION_REQUIRED
                        ) {
                            PostManageUiState(
                                phase = PostManagePhase.AUTHORIZATION_REQUIRED,
                                target = request.target,
                                operation = request.operation,
                                snapshot = previousSnapshot,
                                completionRevision = completionRevision,
                            )
                        } else {
                            failure(
                                target = request.target,
                                kind = result.kind.toFailureKind(),
                                operation = request.operation,
                                snapshot = previousSnapshot,
                                retryable = result.retryable,
                                retryAfterMs = result.retryAfterMs,
                                httpStatusCode = result.httpStatusCode,
                                failureDetails = result.failureDetails,
                            )
                        }
                }
            }
        } finally {
            operationMutex.unlock()
        }
    }

    suspend fun beginAuthorization(): AuthBrowserLaunchResult {
        val request = pendingMutation?.takeIf {
            mutableUiState.value.phase == PostManagePhase.AUTHORIZATION_REQUIRED
        } ?: return AuthBrowserLaunchResult.NotStarted
        val capability = capabilityFor(request.operation)
            ?: return configurationFailure(request)
        val clientMode = clientModeFor(request.operation)
            ?: return configurationFailure(request)
        if (activeAuthenticatedAccount(request.target.accountStableId) == null) {
            mutableUiState.value = failure(
                target = request.target,
                kind = PostManageFailureKind.ACCOUNT_CHANGED,
                operation = request.operation,
                snapshot = mutableUiState.value.snapshot,
            )
            return AuthBrowserLaunchResult.NotStarted
        }
        mutableUiState.value = mutableUiState.value.copy(
            phase = PostManagePhase.AUTHORIZING,
            failureKind = null,
        )
        return try {
            val authorizationUrl =
                capability.beginAuthorization(request.target.accountStableId)
            mutableUiState.value = mutableUiState.value.copy(
                phase = PostManagePhase.AWAITING_CALLBACK,
            )
            AuthBrowserLaunchResult.Ready(
                authorizationUrl = authorizationUrl,
                clientMode = clientMode,
            )
        } catch (cancelled: CancellationException) {
            // COMPOSERAUDIT01_A_CANCELLED_AUTHORIZATION_START_IS_RETHROWN_V1 (code review 2026-11-28): nothing
            // is left waiting and no authorization failure is shown.
            capability.cancelPendingAuthorization()
            mutableUiState.value = mutableUiState.value.copy(phase = PostManagePhase.AUTHORIZATION_REQUIRED)
            throw cancelled
        } catch (_: Exception) {
            capability.cancelPendingAuthorization()
            mutableUiState.value = failure(
                target = request.target,
                kind = PostManageFailureKind.AUTHORIZATION,
                operation = request.operation,
                snapshot = mutableUiState.value.snapshot,
                retryable = true,
            )
            AuthBrowserLaunchResult.NotStarted
        }
    }

    fun browserLaunchFailed() {
        val request = pendingMutation ?: return
        capabilityFor(request.operation)?.cancelPendingAuthorization()
        mutableUiState.value = failure(
            target = request.target,
            kind = PostManageFailureKind.BROWSER_LAUNCH,
            operation = request.operation,
            snapshot = mutableUiState.value.snapshot,
            retryable = true,
        )
    }

    fun cancelPendingAuthorization() {
        val request = pendingMutation ?: return
        if (
            mutableUiState.value.phase !in setOf(
                PostManagePhase.AUTHORIZATION_REQUIRED,
                PostManagePhase.AUTHORIZING,
                PostManagePhase.AWAITING_CALLBACK,
            )
        ) {
            return
        }
        capabilityFor(request.operation)?.cancelPendingAuthorization()
        pendingMutation = null
        mutableUiState.value = PostManageUiState(
            target = request.target,
            snapshot = mutableUiState.value.snapshot,
            completionRevision = completionRevision,
        )
    }

    fun reset() {
        if (mutableUiState.value.inProgress) return
        pendingMutation = null
        mutableUiState.value =
            PostManageUiState(completionRevision = completionRevision)
    }

    suspend fun handlePersistedAuthorizationRoute(
        resultToken: String,
        contextKey: String?,
    ): Boolean {
        val context =
            PostManageAuthorizationContext.fromWireKey(contextKey)
                ?: return true
        val capability = authorizationCapabilityFor(context)
            ?: run {
                failPendingRequestForContext(
                    context = context,
                    kind = PostManageFailureKind.CONFIGURATION,
                )
                return true
            }

        if (resultToken == AUTH_CALLBACK_CANCELLED_TOKEN) {
            capability.cancelPendingAuthorization()
            cancelPendingRequestForContext(context)
            return true
        }

        if (!capability.hasStoredCallback()) {
            capability.cancelPendingAuthorization()
            failPendingRequestForContext(
                context = context,
                kind = PostManageFailureKind.CALLBACK,
                retryable = true,
            )
            return true
        }

        completePersistedAuthorization(
            context = context,
            capability = capability,
        )
        return true
    }

    suspend fun resumePersistedAuthorizationRouteIfPresent(
        contextKey: String?,
    ): Boolean {
        val context =
            PostManageAuthorizationContext.fromWireKey(contextKey)
                ?: return true
        val capability = authorizationCapabilityFor(context)
            ?: run {
                failPendingRequestForContext(
                    context = context,
                    kind = PostManageFailureKind.CONFIGURATION,
                )
                return true
            }

        return when {
            capability.hasStoredCallback() -> {
                completePersistedAuthorization(
                    context = context,
                    capability = capability,
                )
                true
            }
            capability.hasPendingAuthorization() -> true
            else -> true
        }
    }

    private suspend fun completePersistedAuthorization(
        context: PostManageAuthorizationContext,
        capability: AuthCommentWriteCapability,
    ) {
        val request = pendingMutation
        val matchingRequest = request?.takeIf {
            PostManageAuthorizationContext.fromOperation(it.operation) == context
        }

        if (matchingRequest != null) {
            mutableUiState.value =
                mutableUiState.value.copy(
                    phase = PostManagePhase.AUTHORIZING,
                )
        }

        when (val result = capability.completePendingAuthorization()) {
            is AuthCommentWriteCapabilityResult.Upgraded -> {
                if (request == null) {
                    return
                }

                if (matchingRequest == null) {
                    pendingMutation = null
                    mutableUiState.value = failure(
                        target = request.target,
                        kind = PostManageFailureKind.CALLBACK,
                        operation = request.operation,
                        snapshot = mutableUiState.value.snapshot,
                    )
                    return
                }

                if (
                    result.accountStableId != matchingRequest.target.accountStableId ||
                    activeAuthenticatedAccount(
                        matchingRequest.target.accountStableId,
                    ) == null
                ) {
                    mutableUiState.value = failure(
                        target = matchingRequest.target,
                        kind = PostManageFailureKind.ACCOUNT_CHANGED,
                        operation = matchingRequest.operation,
                        snapshot = mutableUiState.value.snapshot,
                    )
                    return
                }

                mutableUiState.value =
                    mutableUiState.value.copy(
                        phase = PostManagePhase.IDLE,
                    )
                mutate(matchingRequest)
            }

            is AuthCommentWriteCapabilityResult.Failed -> {
                if (request == null) {
                    return
                }

                if (matchingRequest == null) {
                    pendingMutation = null
                    mutableUiState.value = failure(
                        target = request.target,
                        kind = PostManageFailureKind.CALLBACK,
                        operation = request.operation,
                        snapshot = mutableUiState.value.snapshot,
                    )
                    return
                }

                mutableUiState.value = failure(
                    target = matchingRequest.target,
                    kind = result.kind.toFailureKind(),
                    operation = matchingRequest.operation,
                    snapshot = mutableUiState.value.snapshot,
                    retryable = result.retryable,
                )
            }
        }
    }

    private fun cancelPendingRequestForContext(
        context: PostManageAuthorizationContext,
    ) {
        val request = pendingMutation ?: return
        if (
            PostManageAuthorizationContext.fromOperation(request.operation) !=
            context
        ) {
            pendingMutation = null
            mutableUiState.value = failure(
                target = request.target,
                kind = PostManageFailureKind.CALLBACK,
                operation = request.operation,
                snapshot = mutableUiState.value.snapshot,
            )
            return
        }

        pendingMutation = null
        mutableUiState.value = PostManageUiState(
            target = request.target,
            snapshot = mutableUiState.value.snapshot,
            completionRevision = completionRevision,
        )
    }

    private fun failPendingRequestForContext(
        context: PostManageAuthorizationContext,
        kind: PostManageFailureKind,
        retryable: Boolean = false,
    ) {
        val request = pendingMutation ?: return
        val matches =
            PostManageAuthorizationContext.fromOperation(request.operation) ==
                context

        if (!matches) {
            pendingMutation = null
        }

        mutableUiState.value = failure(
            target = request.target,
            kind = if (matches) kind else PostManageFailureKind.CALLBACK,
            operation = request.operation,
            snapshot = mutableUiState.value.snapshot,
            retryable = matches && retryable,
        )
    }

    private fun authorizationCapabilityFor(
        context: PostManageAuthorizationContext,
    ): AuthCommentWriteCapability? = when (context) {
        PostManageAuthorizationContext.FLAIR -> flairCapability
        PostManageAuthorizationContext.MODERATION -> moderationCapability
        PostManageAuthorizationContext.EDIT -> editCapability
    }

    private fun capabilityFor(
        operation: PostManageOperation,
    ): AuthCommentWriteCapability? =
        authorizationCapabilityFor(
            PostManageAuthorizationContext.fromOperation(operation),
        )

    private fun clientModeFor(
        operation: PostManageOperation,
    ): OAuthClientMode? = when (operation) {
        PostManageOperation.FLAIR_ACCESS,
        PostManageOperation.SET_FLAIR,
        -> flairClientMode
        PostManageOperation.SET_NSFW,
        PostManageOperation.SET_SPOILER,
        -> moderationClientMode
        PostManageOperation.SET_SEND_REPLIES -> editClientMode
    }

    private suspend fun configurationFailure(
        request: PostManageMutationRequest,
    ): AuthBrowserLaunchResult {
        mutableUiState.value = failure(
            target = request.target,
            kind = PostManageFailureKind.CONFIGURATION,
            operation = request.operation,
            snapshot = mutableUiState.value.snapshot,
        )
        return AuthBrowserLaunchResult.NotStarted
    }

    /**
     * Reddit's current values for the post, or null when they cannot be read or the
     * account changed meanwhile (POSTMANAGEREVIEW01_THE_ACCOUNT_IS_CHECKED_AT_DISPATCH_V1).
     */
    private suspend fun readBack(request: PostManageMutationRequest): PostManageSnapshot? {
        if (activeAuthenticatedAccount(request.target.accountStableId) == null) return null
        val reloaded = try {
            manager?.load(request.target)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        return (reloaded as? AuthenticatedPostManageLoadResult.Loaded)?.snapshot
    }

    private fun activeAuthenticatedAccount(accountStableId: String) =
        accountDirectory?.snapshot()?.let { snapshot ->
            snapshot.accounts.firstOrNull { account ->
                account.stableId == accountStableId &&
                    account.stableId == snapshot.activeAccountId &&
                    account.source == AccountSessionSource.AUTHENTICATED
            }
        }

    private fun isOwner(activeUsername: String?, author: String?): Boolean =
        ownContentActions(
            activeUsername = activeUsername,
            author = author,
            contentType = OwnContentType.OTHER_POST,
        ).canDelete

    private fun failure(
        target: PostManageTarget,
        kind: PostManageFailureKind,
        operation: PostManageOperation? = null,
        snapshot: PostManageSnapshot? = null,
        retryable: Boolean = false,
        retryAfterMs: Long? = null,
        httpStatusCode: Int? = null,
        failureDetails: FailureDetails? = null,
    ) = PostManageUiState(
        phase = PostManagePhase.FAILED,
        target = target,
        operation = operation,
        snapshot = snapshot,
        failureKind = kind,
        retryable = retryable,
        retryAfterMs = retryAfterMs,
        httpStatusCode = httpStatusCode,
        failureDetails = failureDetails,
        completionRevision = completionRevision,
    )
}

private fun AuthCommentWriteCapabilityFailureKind.toFailureKind() =
    when (this) {
        AuthCommentWriteCapabilityFailureKind.ACCOUNT ->
            PostManageFailureKind.ACCOUNT_CHANGED
        AuthCommentWriteCapabilityFailureKind.CALLBACK ->
            PostManageFailureKind.CALLBACK
        AuthCommentWriteCapabilityFailureKind.TOKEN_EXCHANGE,
        AuthCommentWriteCapabilityFailureKind.IDENTITY,
        AuthCommentWriteCapabilityFailureKind.SCOPE,
        -> PostManageFailureKind.AUTHORIZATION
        AuthCommentWriteCapabilityFailureKind.STORAGE ->
            PostManageFailureKind.SESSION
    }

private fun AuthenticatedPostManageFailureKind.toFailureKind() =
    when (this) {
        AuthenticatedPostManageFailureKind.VALIDATION ->
            PostManageFailureKind.PROTOCOL
        AuthenticatedPostManageFailureKind.ALREADY_MUTATING ->
            PostManageFailureKind.ALREADY_MUTATING
        AuthenticatedPostManageFailureKind.AUTHORIZATION_REQUIRED ->
            PostManageFailureKind.AUTHORIZATION
        AuthenticatedPostManageFailureKind.SESSION ->
            PostManageFailureKind.SESSION
        AuthenticatedPostManageFailureKind.RATE_LIMIT ->
            PostManageFailureKind.RATE_LIMIT
        AuthenticatedPostManageFailureKind.HTTP ->
            PostManageFailureKind.HTTP
        AuthenticatedPostManageFailureKind.TRANSPORT ->
            PostManageFailureKind.TRANSPORT
        AuthenticatedPostManageFailureKind.PROTOCOL ->
            PostManageFailureKind.PROTOCOL
        AuthenticatedPostManageFailureKind.ACCOUNT_CHANGED ->
            PostManageFailureKind.ACCOUNT_CHANGED
    }

internal fun postManageOutcomeUnknown(statusCode: Int?): Boolean =
    statusCode != null && (statusCode in 500..599 || statusCode == 408 || statusCode == 421 || statusCode == 425)

/**
 * Whether Reddit's [PostManageSnapshot] carries the change: the same switch value, or
 * for flair the same template (Reddit's own text wins) or no flair.
 */
internal fun PostManageSnapshot.carries(request: PostManageMutationRequest): Boolean = when (request.operation) {
    PostManageOperation.SET_FLAIR ->
        if (request.flairTemplateId == null) flairTemplateId == null && flairText == null
        else flairTemplateId == request.flairTemplateId
    else -> applyPostManageMutation(this, request) == this
}
