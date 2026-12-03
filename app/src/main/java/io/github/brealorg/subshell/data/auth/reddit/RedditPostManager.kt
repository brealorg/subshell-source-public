package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.data.account.PostManageMutationRequest
import io.github.brealorg.subshell.data.account.PostManageOperation
import io.github.brealorg.subshell.data.account.PostManageSnapshot
import io.github.brealorg.subshell.data.account.PostManageTarget
import io.github.brealorg.subshell.data.auth.AuthAccountSessionCoordinator
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.auth.toFailureDetails
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.error.redditWriteProtocolFailureDetails
import io.github.brealorg.subshell.data.error.redditWriteProviderFailureDetails
import io.github.brealorg.subshell.data.error.redditWriteRetryAfterMs
import io.github.brealorg.subshell.data.error.redditWriteTransportFailureDetails
import io.github.brealorg.subshell.data.network.NetworkClock
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.data.network.SystemNetworkClock
import io.github.brealorg.subshell.data.network.reddit.RedditPostManageLoadNetworkResult
import io.github.brealorg.subshell.data.network.reddit.RedditPostManageMutationNetworkResult
import io.github.brealorg.subshell.data.network.reddit.RedditPostManageNetworkDataSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import okhttp3.Call

internal enum class AuthenticatedPostManageFailureKind {
    VALIDATION,
    ALREADY_MUTATING,
    AUTHORIZATION_REQUIRED,
    SESSION,
    RATE_LIMIT,
    HTTP,
    TRANSPORT,
    PROTOCOL,
    ACCOUNT_CHANGED,
}

internal sealed interface AuthenticatedPostManageLoadResult {
    data class Loaded(
        val snapshot: PostManageSnapshot,
    ) : AuthenticatedPostManageLoadResult

    data class Failed(
        val kind: AuthenticatedPostManageFailureKind,
        val retryable: Boolean = false,
        val retryAfterMs: Long? = null,
        val httpStatusCode: Int? = null,
        val failureDetails: FailureDetails? = null,
    ) : AuthenticatedPostManageLoadResult
}

internal sealed interface AuthenticatedPostManageMutationResult {
    data object Updated : AuthenticatedPostManageMutationResult

    data class Failed(
        val kind: AuthenticatedPostManageFailureKind,
        val retryable: Boolean = false,
        val retryAfterMs: Long? = null,
        val httpStatusCode: Int? = null,
        val failureDetails: FailureDetails? = null,
    ) : AuthenticatedPostManageMutationResult
}

internal interface AuthenticatedPostManager {
    suspend fun load(target: PostManageTarget): AuthenticatedPostManageLoadResult

    suspend fun mutate(
        request: PostManageMutationRequest,
    ): AuthenticatedPostManageMutationResult
}

internal class ConfiguredRedditPostManager(
    private val accountCoordinator: AuthAccountSessionCoordinator,
    private val callFactory: Call.Factory,
    private val endpoint: NetworkEndpoint,
    private val userAgent: String,
    private val json: Json = SubshellNetworkJson.providerJson,
    private val networkClock: NetworkClock = SystemNetworkClock,
) : AuthenticatedPostManager {
    private val mutationMutex = Mutex()

    override suspend fun load(
        target: PostManageTarget,
    ): AuthenticatedPostManageLoadResult {
        val session = when (
            val result = accountCoordinator.ensureAccessTokenForAccount(
                accountStableId = target.accountStableId,
                requiredScopes = setOf("read"),
            )
        ) {
            is AuthSessionResult.Authenticated -> result.session
            is AuthSessionResult.EndpointFailure -> return failedLoad(
                kind = AuthenticatedPostManageFailureKind.SESSION,
                retryable = result.result.toFailureDetails().retryable == true,
                failureDetails = result.result.toFailureDetails(),
            )
            AuthSessionResult.ClientConfigurationMismatch,
            AuthSessionResult.NoPendingCallback,
            AuthSessionResult.ReauthenticationRequired,
            AuthSessionResult.StorageFailure,
            is AuthSessionResult.AuthorizationDenied,
            -> return failedLoad(AuthenticatedPostManageFailureKind.SESSION)
        }
        if (!stillActive(target.accountStableId)) {
            return failedLoad(AuthenticatedPostManageFailureKind.ACCOUNT_CHANGED)
        }
        val result = dataSource(session.tokens.accessToken).load(
            postFullname = target.postFullname,
            flairScopeGranted = session.tokens.grants(setOf("flair")),
        )
        return when (result) {
            is RedditPostManageLoadNetworkResult.Loaded ->
                AuthenticatedPostManageLoadResult.Loaded(result.snapshot)
            is RedditPostManageLoadNetworkResult.HttpFailure ->
                loadHttpFailure(
                    statusCode = result.statusCode,
                    retryable = result.retryable,
                    retryAfterMs =
                        redditWriteRetryAfterMs(result.metadata, rateLimited = result.statusCode == 429),
                )
            is RedditPostManageLoadNetworkResult.TransportFailure ->
                failedLoad(
                    kind = AuthenticatedPostManageFailureKind.TRANSPORT,
                    retryable = result.retryable,
                    failureDetails = redditWriteTransportFailureDetails(
                        result.kind,
                        result.retryable,
                    ),
                )
            is RedditPostManageLoadNetworkResult.ProtocolFailure ->
                failedLoad(
                    AuthenticatedPostManageFailureKind.PROTOCOL,
                    failureDetails = redditWriteProtocolFailureDetails(result.kind, result.jsonPath),
                )
        }
    }

    override suspend fun mutate(
        request: PostManageMutationRequest,
    ): AuthenticatedPostManageMutationResult {
        if (!mutationMutex.tryLock()) {
            return failedMutation(
                AuthenticatedPostManageFailureKind.ALREADY_MUTATING,
            )
        }
        return try {
            val requiredScopes = when (request.operation) {
                PostManageOperation.FLAIR_ACCESS,
                PostManageOperation.SET_FLAIR,
                -> setOf("flair")
                PostManageOperation.SET_NSFW,
                PostManageOperation.SET_SPOILER,
                -> setOf("modposts")
                PostManageOperation.SET_SEND_REPLIES -> setOf("edit")
            }
            val session = when (
                val result = accountCoordinator.ensureAccessTokenForAccount(
                    accountStableId = request.target.accountStableId,
                    requiredScopes = requiredScopes,
                )
            ) {
                is AuthSessionResult.Authenticated -> result.session
                // CORRECT02_TRANSIENT_SESSION_FAILURE_IS_NOT_SIGN_IN_V1 (OCB-516):
                // as load() does, a failed refresh or store read is a session
                // problem (retryable when the refresh was), not a new authorization.
                is AuthSessionResult.EndpointFailure -> return failedMutation(
                    kind = AuthenticatedPostManageFailureKind.SESSION,
                    retryable = result.result.toFailureDetails().retryable == true,
                    failureDetails = result.result.toFailureDetails(),
                )
                AuthSessionResult.StorageFailure,
                AuthSessionResult.NoPendingCallback,
                -> return failedMutation(
                    AuthenticatedPostManageFailureKind.SESSION,
                    retryable = true,
                )
                AuthSessionResult.ClientConfigurationMismatch,
                AuthSessionResult.ReauthenticationRequired,
                is AuthSessionResult.AuthorizationDenied,
                -> return failedMutation(
                    AuthenticatedPostManageFailureKind.AUTHORIZATION_REQUIRED,
                )
            }
            // POSTMANAGEREVIEW01_THE_ACCOUNT_IS_CHECKED_AT_DISPATCH_V1: the token step can
            // refresh over the network; an account switch meanwhile sends nothing as the
            // account that is no longer active.
            if (!stillActive(request.target.accountStableId)) {
                return failedMutation(AuthenticatedPostManageFailureKind.ACCOUNT_CHANGED)
            }
            if (request.operation == PostManageOperation.FLAIR_ACCESS) {
                return AuthenticatedPostManageMutationResult.Updated
            }
            when (val result = dataSource(session.tokens.accessToken).mutate(request)) {
                is RedditPostManageMutationNetworkResult.Updated ->
                    AuthenticatedPostManageMutationResult.Updated
                is RedditPostManageMutationNetworkResult.Rejected ->
                    failedMutation(
                        kind = AuthenticatedPostManageFailureKind.HTTP,
                        failureDetails = redditWriteProviderFailureDetails(
                            code = result.errors.first().code,
                            message = result.errors.first().message,
                            retryable = false,
                        ),
                    )
                is RedditPostManageMutationNetworkResult.HttpFailure ->
                    mutationHttpFailure(
                        statusCode = result.statusCode,
                        retryable = result.retryable,
                        retryAfterMs =
                            redditWriteRetryAfterMs(result.metadata, rateLimited = result.statusCode == 429),
                    )
                is RedditPostManageMutationNetworkResult.TransportFailure ->
                    failedMutation(
                        kind = AuthenticatedPostManageFailureKind.TRANSPORT,
                        retryable = result.retryable,
                        failureDetails = redditWriteTransportFailureDetails(
                            result.kind,
                            result.retryable,
                        ),
                    )
                is RedditPostManageMutationNetworkResult.ProtocolFailure ->
                    failedMutation(
                        AuthenticatedPostManageFailureKind.PROTOCOL,
                        failureDetails = redditWriteProtocolFailureDetails(result.kind, result.jsonPath),
                    )
            }
        } finally {
            mutationMutex.unlock()
        }
    }

    private fun stillActive(accountStableId: String): Boolean =
        accountCoordinator.activeAuthenticatedAccountId() == accountStableId

    private fun dataSource(accessToken: String) =
        RedditPostManageNetworkDataSource(
            SubshellHttpClient(
                callFactory = callFactory,
                endpoint = endpoint,
                json = json,
                userAgent = userAgent,
                bearerTokenProvider = { accessToken },
                clock = networkClock,
            ),
        )

    private fun loadHttpFailure(
        statusCode: Int,
        retryable: Boolean,
        retryAfterMs: Long?,
    ): AuthenticatedPostManageLoadResult.Failed {
        val details = FailureDetails(
            httpStatusCode = statusCode,
            retryAfterMs = retryAfterMs,
            retryable = retryable,
        )
        // POSTMANAGEREVIEW01_A_REFUSAL_IS_NOT_A_MISSING_PERMISSION_V1: a missing scope is
        // found before the request (ensureAccessTokenForAccount); a 403 from Reddit is a
        // refusal (not a moderator with that permission, a private or banned community),
        // which authorizing again never fixes, and a 401 is the session.
        return when {
            statusCode == 401 ->
                failedLoad(
                    kind = AuthenticatedPostManageFailureKind.SESSION,
                    retryable = true,
                    httpStatusCode = statusCode,
                    failureDetails = details.copy(retryable = true),
                )
            statusCode == 403 ->
                failedLoad(
                    kind = AuthenticatedPostManageFailureKind.HTTP,
                    httpStatusCode = statusCode,
                    failureDetails = details.copy(retryable = false),
                )
            statusCode == 429 ->
                failedLoad(
                    kind = AuthenticatedPostManageFailureKind.RATE_LIMIT,
                    retryable = true,
                    retryAfterMs = retryAfterMs,
                    httpStatusCode = statusCode,
                    failureDetails = details.copy(retryable = true),
                )
            else ->
                failedLoad(
                    kind = AuthenticatedPostManageFailureKind.HTTP,
                    retryable = retryable,
                    httpStatusCode = statusCode,
                    failureDetails = details,
                )
        }
    }

    private fun mutationHttpFailure(
        statusCode: Int,
        retryable: Boolean,
        retryAfterMs: Long?,
    ): AuthenticatedPostManageMutationResult.Failed {
        val details = FailureDetails(
            httpStatusCode = statusCode,
            retryAfterMs = retryAfterMs,
            retryable = retryable,
        )
        // POSTMANAGEREVIEW01_A_REFUSAL_IS_NOT_A_MISSING_PERMISSION_V1: a missing scope is
        // found before the request (ensureAccessTokenForAccount); a 403 from Reddit is a
        // refusal (not a moderator with that permission, a private or banned community),
        // which authorizing again never fixes, and a 401 is the session.
        return when {
            statusCode == 401 ->
                failedMutation(
                    kind = AuthenticatedPostManageFailureKind.SESSION,
                    retryable = true,
                    httpStatusCode = statusCode,
                    failureDetails = details.copy(retryable = true),
                )
            statusCode == 403 ->
                failedMutation(
                    kind = AuthenticatedPostManageFailureKind.HTTP,
                    httpStatusCode = statusCode,
                    failureDetails = details.copy(retryable = false),
                )
            statusCode == 429 ->
                failedMutation(
                    kind = AuthenticatedPostManageFailureKind.RATE_LIMIT,
                    retryable = true,
                    retryAfterMs = retryAfterMs,
                    httpStatusCode = statusCode,
                    failureDetails = details.copy(retryable = true),
                )
            else ->
                failedMutation(
                    kind = AuthenticatedPostManageFailureKind.HTTP,
                    retryable = retryable,
                    httpStatusCode = statusCode,
                    failureDetails = details,
                )
        }
    }

    private fun failedLoad(
        kind: AuthenticatedPostManageFailureKind,
        retryable: Boolean = false,
        retryAfterMs: Long? = null,
        httpStatusCode: Int? = null,
        failureDetails: FailureDetails? = null,
    ) = AuthenticatedPostManageLoadResult.Failed(
        kind = kind,
        retryable = retryable,
        retryAfterMs = retryAfterMs,
        httpStatusCode = httpStatusCode,
        failureDetails = failureDetails,
    )

    private fun failedMutation(
        kind: AuthenticatedPostManageFailureKind,
        retryable: Boolean = false,
        retryAfterMs: Long? = null,
        httpStatusCode: Int? = null,
        failureDetails: FailureDetails? = null,
    ) = AuthenticatedPostManageMutationResult.Failed(
        kind = kind,
        retryable = retryable,
        retryAfterMs = retryAfterMs,
        httpStatusCode = httpStatusCode,
        failureDetails = failureDetails,
    )
}
