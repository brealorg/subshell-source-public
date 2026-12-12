package io.github.brealorg.subshell.data.auth

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.RedditFeedSort
import io.github.brealorg.subshell.data.RedditMainFeed
import io.github.brealorg.subshell.data.auth.reddit.RedditOAuth
import io.github.brealorg.subshell.data.auth.reddit.RedditOfflineSourceReader
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.model.Post
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** OFFLINENIGHT02_A_SAVE_NEVER_TOUCHES_THE_READERS_FEED_V1: one page of a source, read as the active account. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflineNight02ReaderTest {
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
    private val store = EncryptedAuthSessionStore(application, cipher = IdentityCipher())
    private val accountId = authenticatedAccountId(OAuthProvider.REDDIT, configuration.clientMode, "t2me")
    private val asked = mutableListOf<String>()
    private var status = 200

    @After
    fun clear() {
        store.clearAll()
    }

    private suspend fun page(
        target: OfflineReadTarget,
        coordinator: AuthAccountSessionCoordinator? = null,
        account: String = accountId,
        after: String? = null,
    ) = RedditOfflineSourceReader(
        callFactory = OkHttpClient.Builder().addInterceptor { chain ->
            asked += chain.request().url.run { encodedPath + "?after=" + queryParameter("after") + "&limit=" + queryParameter("limit") }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("m")
                .body(LISTING.toResponseBody("application/json".toMediaType()))
                .build()
        }.build(),
        endpoint = NetworkEndpoint.https("https://oauth.reddit.test/"),
        userAgent = "subshell-test/1.0",
        configuration = configuration,
        accountCoordinator = coordinator ?: signedIn(),
        ioDispatcher = Dispatchers.Unconfined,
    ).page(account, target, after, 50)

    @Test
    fun eachKindOfSourceIsReadFromItsOwnList() = runBlocking {
        val home = page(OfflineReadTarget(mainFeed = RedditMainFeed.HOME, sort = RedditFeedSort.HOT))
        assertEquals(listOf("t3_abc"), home?.posts?.map(Post::id))
        assertEquals("t3_abc", home?.nextCursor)
        val _ = page(OfflineReadTarget(communityName = "celebs"), after = "t3_x")
        val _ = page(OfflineReadTarget(customFeedPath = "/user/me/m/celebs/"))

        assertEquals("/hot?after=null&limit=50", asked[0])
        assertEquals("/r/celebs/hot?after=t3_x&limit=50", asked[1])
        assertEquals("/user/me/m/celebs/hot?after=null&limit=50", asked[2])
    }

    @Test
    fun anotherAccountThanTheActiveOneReadsNothing() = runBlocking {
        assertNull(page(OfflineReadTarget(communityName = "celebs"), account = "reddit:someone-else"))
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun aRefusalCarriesItsStatus() {
        status = 403
        val failure = assertThrows(CommunityReadFailure::class.java) {
            runBlocking { page(OfflineReadTarget(communityName = "celebs")) }
        }
        assertEquals(403, failure.details.httpStatusCode)
    }

    @Test
    fun aTokenThatCannotBeRefreshedWithoutANetworkIsNotAMissingSignIn() {
        val failure = assertThrows(CommunityReadFailure::class.java) {
            runBlocking {
                page(
                    OfflineReadTarget(communityName = "celebs"),
                    coordinator = signedIn(expiresAt = 1L, tokenNetwork = { throw IOException("no network") }),
                )
            }
        }
        assertNotNull(failure.details.transportKind)
    }

    private suspend fun signedIn(expiresAt: Long = Long.MAX_VALUE, tokenNetwork: () -> Nothing = { error("no token request expected") }): AuthAccountSessionCoordinator {
        store.clearAll()
        store.saveAccountRegistry(
            StoredAuthAccountRegistry(
                accounts = listOf(
                    StoredAuthAccountRecord(
                        accountId = accountId,
                        provider = OAuthProvider.REDDIT,
                        providerAccountId = "t2me",
                        username = "me",
                        createdAtEpochMs = 1L,
                        lastUsedAtEpochMs = 1L,
                        clientMode = configuration.clientMode,
                    ),
                ),
                activeAccountId = accountId,
            ),
        )
        store.saveSession(
            accountId,
            StoredOAuthSession(
                provider = OAuthProvider.REDDIT,
                tokens = OAuthTokenSet(
                    "access",
                    "refresh",
                    "bearer",
                    RedditOAuth.coreReadScopes.joinToString(" "),
                    expiresAt,
                ),
                identity = AuthAccountIdentity(providerAccountId = "t2me", username = "me"),
                clientMode = configuration.clientMode,
                clientIdFingerprint = configuration.clientIdFingerprint,
            ),
        )
        val coordinator = AuthAccountSessionCoordinator(
            configuration = configuration,
            store = store,
            tokenClient = OAuthTokenEndpointClient(
                callFactory = OkHttpClient.Builder().addInterceptor { tokenNetwork() }.build(),
                configuration = configuration,
                userAgent = "subshell-test/1.0",
            ),
            identityClient = OAuthAccountIdentityClient { error("no network in this test") },
            localFixtureUsernames = listOf("subshell"),
            storageDispatcher = Dispatchers.Unconfined,
        )
        coordinator.hydratedSnapshot()
        return coordinator
    }

    private class IdentityCipher : AuthCipher {
        override fun encrypt(plaintext: ByteArray): ByteArray = plaintext
        override fun decrypt(envelope: ByteArray): ByteArray = envelope
        override fun deleteKey() = Unit
    }

    private companion object {
        const val LISTING =
            """{"kind":"Listing","data":{"after":"t3_abc","children":[{"kind":"t3","data":{"id":"abc","name":"t3_abc","author":"me","title":"A post","subreddit":"celebs","subreddit_name_prefixed":"r/celebs","created_utc":1700000000,"score":1,"num_comments":0,"permalink":"/r/celebs/comments/abc/a_post/"}}]}}"""
    }
}
