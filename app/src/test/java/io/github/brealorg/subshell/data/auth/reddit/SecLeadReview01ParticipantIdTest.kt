package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.data.auth.AuthAccountIdentity
import io.github.brealorg.subshell.data.auth.AuthInboxReadCapability
import io.github.brealorg.subshell.data.auth.AuthInboxReadCapabilityResult
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.auth.OAuthClientMode
import io.github.brealorg.subshell.data.auth.OAuthProvider
import io.github.brealorg.subshell.data.auth.OAuthTokenSet
import io.github.brealorg.subshell.data.auth.StoredOAuthSession
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SECLEAD06REVIEW01 (review of SECLEAD01-07): a refusal is Reddit's HTTP answer, not a sign-in,
 * and an unreadable answer is a protocol failure, not a user who does not exist.
 */
class SecLeadReview01ParticipantIdTest {
    private fun source(code: Int, body: String) = OAuthRedditChatParticipantIdSource(
        capability = object : AuthInboxReadCapability {
            override suspend fun beginAuthorization(accountStableId: String): String = error("not used")
            override suspend fun hasScopeGrant(accountStableId: String): Boolean = true
            override fun hasPendingAuthorization(): Boolean = false
            override fun hasStoredCallback(): Boolean = false
            override fun cancelPendingAuthorization() = Unit
            override suspend fun completePendingAuthorization(): AuthInboxReadCapabilityResult = error("not used")
            override suspend fun ensureAuthorized(accountStableId: String): AuthSessionResult =
                AuthSessionResult.Authenticated(
                    StoredOAuthSession(
                        provider = OAuthProvider.REDDIT,
                        tokens = OAuthTokenSet("access-value", "refresh", "bearer", "read", Long.MAX_VALUE),
                        identity = AuthAccountIdentity(providerAccountId = "t2me", username = "me"),
                        clientMode = OAuthClientMode.REDREADER_COMPATIBILITY,
                    ),
                )
        },
        callFactory = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("answer")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build(),
        endpoint = NetworkEndpoint.https("https://oauth.reddit.com/"),
        userAgent = "test-agent",
    )

    private fun resolve(code: Int, body: String) = runBlocking { source(code, body).matrixUserIdOf("reddit:me", "alice") }

    @Test
    fun aRefusalIsHttpNotASignIn() {
        assertEquals(RedditChatParticipantIdResult.Http(403), resolve(403, """{"message":"Forbidden"}"""))
        assertEquals(RedditChatParticipantIdResult.Session, resolve(401, """{"message":"Unauthorized"}"""))
    }

    @Test
    fun anUnreadableAnswerIsAProtocolFailure() {
        assertEquals(RedditChatParticipantIdResult.Protocol, resolve(200, "not json"))
        assertEquals(
            RedditChatParticipantIdResult.Found("@t2_abc:reddit.com"),
            resolve(200, """{"kind":"t2","data":{"id":"abc","name":"Alice"}}"""),
        )
    }
}
