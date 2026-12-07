package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.data.auth.AuthInboxReadCapability
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.network.JsonGetRequest
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.NetworkResult
import io.github.brealorg.subshell.data.network.SubshellHttpClient
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call

/**
 * SECLEAD06_THE_PEER_IS_BOUND_BY_ITS_ACCOUNT_ID_V1 (security audit run 1, lead 6): a Direct
 * Chat names its peer by Reddit username only. The Matrix room and the peer used to be picked
 * by the `displayname` of a room member (or the directory's `display_name`), a value the member
 * writes, so another chat partner could take a name and receive the reader's images or have
 * their messages shown under it. The peer is now the Matrix user Reddit gives the account itself,
 * `@t2_<account id>:reddit.com`, with the id read from Reddit's own profile of that username.
 */
internal sealed interface RedditChatParticipantIdResult {
    /** [matrixUserId] is `@t2_<id>:reddit.com`. */
    data class Found(val matrixUserId: String) : RedditChatParticipantIdResult
    data object NotFound : RedditChatParticipantIdResult
    data object Session : RedditChatParticipantIdResult
    data object Transport : RedditChatParticipantIdResult
    data class Http(val statusCode: Int) : RedditChatParticipantIdResult

    /** Reddit answered with something that is not a profile (SECLEAD06REVIEW01). */
    data object Protocol : RedditChatParticipantIdResult
}

internal fun interface RedditChatParticipantIdSource {
    suspend fun matrixUserIdOf(accountStableId: String, participantUsername: String): RedditChatParticipantIdResult

    companion object {
        /** Binds nobody: rooms stay unavailable. The production wiring passes the OAuth one. */
        val Unbound = RedditChatParticipantIdSource { _, _ -> RedditChatParticipantIdResult.NotFound }
    }
}

internal fun redditMatrixUserIdOf(redditAccountId: String): String =
    "@t2_${redditAccountId.trim().removePrefix("t2_")}:reddit.com"

/** Reads `GET /user/{name}/about` with the account's own OAuth session; remembers each answer. */
internal class OAuthRedditChatParticipantIdSource(
    private val capability: AuthInboxReadCapability,
    private val callFactory: Call.Factory,
    private val endpoint: NetworkEndpoint,
    private val userAgent: String,
    private val json: Json = SubshellNetworkJson.providerJson,
) : RedditChatParticipantIdSource {
    private val known = ConcurrentHashMap<Pair<String, String>, String>()

    override suspend fun matrixUserIdOf(
        accountStableId: String,
        participantUsername: String,
    ): RedditChatParticipantIdResult {
        val name = participantUsername.trim().removePrefix("u/").removePrefix("/u/")
        if (name.isEmpty()) return RedditChatParticipantIdResult.NotFound
        val cacheKey = accountStableId to name.lowercase()
        known[cacheKey]?.let { return RedditChatParticipantIdResult.Found(it) }
        val session = when (val authorization = capability.ensureAuthorized(accountStableId)) {
            is AuthSessionResult.Authenticated -> authorization.session
            else -> return RedditChatParticipantIdResult.Session
        }
        val accessToken = session.tokens.accessToken
        val httpClient = SubshellHttpClient(
            callFactory = callFactory,
            endpoint = endpoint,
            json = json,
            userAgent = userAgent,
            // AUTH17_SESSION_BOUND_BEARER_V1: a 401 marks this token expired.
            bearerTokenProvider = capability.bearerTokenProvider(accessToken),
            maxJsonBodyBytes = MAX_ABOUT_BODY_BYTES,
        )
        return when (
            val result = httpClient.getJson(
                request = JsonGetRequest(
                    pathSegments = listOf("user", name, "about"),
                    queryParameters = listOf("raw_json" to "1"),
                ),
                deserializer = ParticipantAboutDto.serializer(),
            )
        ) {
            is NetworkResult.Success -> {
                val about = result.value.data
                val id = about?.id?.trim()?.takeIf(String::isNotEmpty)
                // The profile must be the one asked for (a rename or redirect is no binding).
                if (id == null || about.name?.equals(name, ignoreCase = true) != true) {
                    RedditChatParticipantIdResult.NotFound
                } else {
                    val matrixUserId = redditMatrixUserIdOf(id)
                    known[cacheKey] = matrixUserId
                    RedditChatParticipantIdResult.Found(matrixUserId)
                }
            }
            is NetworkResult.HttpFailure -> when (result.statusCode) {
                // SECLEAD06REVIEW01_A_REFUSAL_IS_NOT_A_SIGN_IN_V1: a 403 is Reddit's refusal (LOW1);
                // only a 401 asks for a new session.
                401 -> RedditChatParticipantIdResult.Session
                404 -> RedditChatParticipantIdResult.NotFound
                else -> RedditChatParticipantIdResult.Http(result.statusCode)
            }
            is NetworkResult.TransportFailure -> RedditChatParticipantIdResult.Transport
            is NetworkResult.ProtocolFailure -> RedditChatParticipantIdResult.Protocol
        }
    }

    private companion object {
        const val MAX_ABOUT_BODY_BYTES = 64L * 1024L
    }
}

@Serializable
private data class ParticipantAboutDto(val data: ParticipantAboutDataDto? = null)

@Serializable
private data class ParticipantAboutDataDto(val id: String? = null, val name: String? = null)
