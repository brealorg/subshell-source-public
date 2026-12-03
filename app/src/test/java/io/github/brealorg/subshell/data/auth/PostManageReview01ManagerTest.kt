package io.github.brealorg.subshell.data.auth

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.PostManageMutationRequest
import io.github.brealorg.subshell.data.account.PostManageOperation
import io.github.brealorg.subshell.data.account.PostManageTarget
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManageFailureKind
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManageLoadResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManageMutationResult
import io.github.brealorg.subshell.data.auth.reddit.ConfiguredRedditPostManager
import io.github.brealorg.subshell.data.auth.reddit.RedditOAuth
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * POSTMANAGEREVIEW01 (review of Manage post, 2026-12-02): a 403 is Reddit's refusal and
 * a 401 the session, never "authorize again"; a write is not sent once another account
 * is active; a flair list Reddit did not answer is unread, one it refused is empty.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PostManageReview01ManagerTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val configuration = OAuthProviderConfiguration(
        provider = OAuthProvider.REDDIT,
        authorizationEndpoint = "https://example.test/authorize".toHttpUrl(),
        tokenEndpoint = "https://example.test/token".toHttpUrl(),
        revokeEndpoint = "https://example.test/revoke".toHttpUrl(),
        clientId = "client-id-123",
        redirectUri = "subshell-auth-test://oauth/callback",
        scopes = RedditOAuth.coreReadScopes,
        permanentAccess = true,
        clientMode = OAuthClientMode.REDREADER_COMPATIBILITY,
    )
    private val me = authenticatedAccountId(OAuthProvider.REDDIT, configuration.clientMode, "t2me")
    private val other = authenticatedAccountId(OAuthProvider.REDDIT, configuration.clientMode, "t2other")
    private val requests = mutableListOf<String>()
    private var mutationCode = 200
    private var flairCode = 200

    private suspend fun manager(active: String = me): ConfiguredRedditPostManager {
        val store = EncryptedAuthSessionStore(application, cipher = IdentityCipher())
        store.clearAll()
        store.saveAccountRegistry(
            StoredAuthAccountRegistry(
                accounts = listOf(record(me, "t2me", "me"), record(other, "t2other", "other")),
                activeAccountId = active,
            ),
        )
        listOf(me to "t2me", other to "t2other").forEach { (id, providerId) ->
            store.saveSession(
                id,
                StoredOAuthSession(
                    provider = OAuthProvider.REDDIT,
                    tokens = OAuthTokenSet(
                        "access-$providerId",
                        "refresh-$providerId",
                        "bearer",
                        (RedditOAuth.coreReadScopes + setOf("flair", "modposts", "edit")).joinToString(" "),
                        Long.MAX_VALUE,
                    ),
                    identity = AuthAccountIdentity(providerAccountId = providerId, username = providerId.drop(2)),
                    clientMode = configuration.clientMode,
                    clientIdFingerprint = configuration.clientIdFingerprint,
                ),
            )
        }
        val coordinator = AuthAccountSessionCoordinator(
            configuration = configuration,
            store = store,
            tokenClient = OAuthTokenEndpointClient(
                callFactory = OkHttpClient(),
                configuration = configuration,
                userAgent = "subshell-test/1.0",
            ),
            identityClient = OAuthAccountIdentityClient { error("no network in this test") },
            localFixtureUsernames = listOf("subshell"),
            storageDispatcher = Dispatchers.Unconfined,
        )
        coordinator.hydratedSnapshot()
        return ConfiguredRedditPostManager(
            accountCoordinator = coordinator,
            callFactory = reddit(),
            endpoint = NetworkEndpoint.https("https://oauth.reddit.test/"),
            userAgent = "subshell-test",
        )
    }

    private fun record(id: String, providerId: String, name: String) = StoredAuthAccountRecord(
        accountId = id,
        provider = OAuthProvider.REDDIT,
        providerAccountId = providerId,
        username = name,
        createdAtEpochMs = 1L,
        lastUsedAtEpochMs = 1L,
        clientMode = configuration.clientMode,
    )

    private fun reddit() = OkHttpClient.Builder().addInterceptor { chain ->
        val path = chain.request().url.encodedPath
        requests += path
        val (code, body) = when {
            path.endsWith("/link_flair_v2") -> flairCode to """[{"id":"tpl-1","text":"Help"}]"""
            chain.request().method == "GET" ->
                200 to """[{"kind":"Listing","data":{"children":[{"kind":"t3","data":{"name":"t3_abc","author":"me","subreddit":"kotlin"}}]}},{"kind":"Listing","data":{"children":[]}}]"""
            else -> mutationCode to "{}"
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(code).message("x")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }.build()

    private val target get() = PostManageTarget(me, "t3_abc", "me", "kotlin")
    private val spoilerOn get() = PostManageMutationRequest(target, PostManageOperation.SET_SPOILER, enabled = true)

    @Test
    fun aRefusalFromRedditIsNotAnAuthorizationToGrantAgain() = runBlocking {
        mutationCode = 403
        val result = manager().mutate(spoilerOn) as AuthenticatedPostManageMutationResult.Failed
        assertEquals(AuthenticatedPostManageFailureKind.HTTP, result.kind)
        assertEquals(403, result.httpStatusCode)
    }

    @Test
    fun anUnauthorizedAnswerIsTheSessionNotAnAuthorization() = runBlocking {
        mutationCode = 401
        val result = manager().mutate(spoilerOn) as AuthenticatedPostManageMutationResult.Failed
        assertEquals(AuthenticatedPostManageFailureKind.SESSION, result.kind)
    }

    @Test
    fun aWriteForAnAccountNoLongerActiveSendsNothing() = runBlocking {
        val result = manager(active = other).mutate(spoilerOn) as AuthenticatedPostManageMutationResult.Failed
        assertEquals(AuthenticatedPostManageFailureKind.ACCOUNT_CHANGED, result.kind)
        assertTrue(requests.toString(), requests.none { it.endsWith("/spoiler") })
    }

    @Test
    fun aFlairListRedditDidNotAnswerIsUnreadAndOneItRefusedIsEmpty() = runBlocking {
        flairCode = 429
        val unread = manager().load(target) as AuthenticatedPostManageLoadResult.Loaded
        assertFalse(unread.snapshot.flairOptionsLoaded)

        flairCode = 403
        val refused = manager().load(target) as AuthenticatedPostManageLoadResult.Loaded
        assertTrue(refused.snapshot.flairOptionsLoaded)
        assertTrue(refused.snapshot.flairOptions.isEmpty())
    }

    private class IdentityCipher : AuthCipher {
        override fun encrypt(plaintext: ByteArray): ByteArray = plaintext
        override fun decrypt(envelope: ByteArray): ByteArray = envelope
        override fun deleteKey() = Unit
    }
}
