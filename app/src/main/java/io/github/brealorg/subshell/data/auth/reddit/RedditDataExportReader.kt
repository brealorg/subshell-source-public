package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.data.auth.AuthProfileHistoryCapability
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.auth.normalizedOAuthScopes
import io.github.brealorg.subshell.data.network.JsonGetRequest
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.NetworkRateLimit
import io.github.brealorg.subshell.data.network.NetworkResponseMetadata
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import kotlinx.serialization.json.JsonElement
import okhttp3.Call

internal sealed interface RedditDataExportAccess {
    data class Granted(
        val grantedScopes: Set<String>,
        val fetch: suspend (JsonGetRequest) -> NetworkResult<JsonElement>,
    ) : RedditDataExportAccess

    /** The account must sign in again (or has signed out). */
    data object SignInRequired : RedditDataExportAccess

    /** Reddit or the device could not give a token now. */
    data object Unavailable : RedditDataExportAccess
}

/**
 * REDDITEXPORT01_EXPORT_YOUR_REDDIT_DATA_V1: the account's token through the
 * profile history capability (the one You › Saved reads with, in either client
 * mode) and a reader that keeps Reddit's answer as JSON. A page of 100 saved
 * posts can pass the usual 2 MB, so the reader allows 8 MB.
 */
internal class RedditDataExportReader(
    private val callFactory: Call.Factory,
    private val endpoint: NetworkEndpoint,
    private val userAgent: String,
    private val capability: AuthProfileHistoryCapability,
) {
    suspend fun open(accountStableId: String): RedditDataExportAccess {
        val session = when (val result = capability.ensureAuthorized(accountStableId)) {
            is AuthSessionResult.Authenticated -> result.session
            AuthSessionResult.ReauthenticationRequired,
            AuthSessionResult.ClientConfigurationMismatch,
            is AuthSessionResult.AuthorizationDenied,
            -> return RedditDataExportAccess.SignInRequired
            is AuthSessionResult.EndpointFailure,
            AuthSessionResult.StorageFailure,
            AuthSessionResult.NoPendingCallback,
            -> return RedditDataExportAccess.Unavailable
        }
        // EXPORTREVIEW01_EVERY_REQUEST_ASKS_FOR_A_CURRENT_TOKEN_V1: an export takes minutes and
        // the token read at the start can run out on the way; each request asks again (a
        // refresh happens only near the end of a token's life) and keeps the last token when
        // the store cannot answer, so the request itself reports the failure.
        var token = session.tokens.accessToken
        var client = exportClient(token)
        return RedditDataExportAccess.Granted(
            grantedScopes = normalizedOAuthScopes(session.tokens.scope),
            fetch = fetch@{ request ->
                val authorization = capability.ensureAuthorized(accountStableId)
                // SECHARDEN03_A_LOGOUT_STOPS_THE_ACCOUNTS_EXPORT_V1: an account that must sign in
                // again (it left the directory) reads nothing more with the last token.
                if (authorization is AuthSessionResult.ReauthenticationRequired) {
                    return@fetch NetworkResult.HttpFailure(
                        statusCode = 401,
                        retryable = false,
                        metadata = NetworkResponseMetadata(401, 0L, NetworkRateLimit(null, null, null), null),
                    )
                }
                val current = (authorization as? AuthSessionResult.Authenticated)
                    ?.session?.tokens?.accessToken
                if (current != null && current != token) {
                    token = current
                    client = exportClient(current)
                }
                client.getJson(request, JsonElement.serializer())
            },
        )
    }

    private fun exportClient(accessToken: String) = SubshellHttpClient(
        callFactory = callFactory,
        endpoint = endpoint,
        json = SubshellNetworkJson.providerJson,
        userAgent = userAgent,
        bearerTokenProvider = capability.bearerTokenProvider(accessToken),
        maxJsonBodyBytes = EXPORT_MAX_PAGE_BYTES,
    )
}

private const val EXPORT_MAX_PAGE_BYTES = 8L * 1024L * 1024L
