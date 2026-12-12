package io.github.brealorg.subshell.data.auth.reddit

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.auth.AuthAccountIdentity
import io.github.brealorg.subshell.data.auth.AuthAccountSessionCoordinator
import io.github.brealorg.subshell.data.auth.AuthCipher
import io.github.brealorg.subshell.data.auth.EncryptedAuthSessionStore
import io.github.brealorg.subshell.data.auth.OAuthAccountIdentityClient
import io.github.brealorg.subshell.data.auth.OAuthClientMode
import io.github.brealorg.subshell.data.auth.OAuthProvider
import io.github.brealorg.subshell.data.auth.OAuthProviderConfiguration
import io.github.brealorg.subshell.data.auth.OAuthTokenEndpointClient
import io.github.brealorg.subshell.data.auth.OAuthTokenSet
import io.github.brealorg.subshell.data.auth.StoredAuthAccountRecord
import io.github.brealorg.subshell.data.auth.StoredAuthAccountRegistry
import io.github.brealorg.subshell.data.auth.StoredOAuthSession
import io.github.brealorg.subshell.data.auth.authenticatedAccountId
import io.github.brealorg.subshell.data.auth.live03CommentCacheKey
import io.github.brealorg.subshell.data.cache.MutableCacheClock
import io.github.brealorg.subshell.data.cache.RoomSubshellCacheStore
import io.github.brealorg.subshell.data.cache.SubshellCacheDatabase
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.model.Comment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import io.github.brealorg.subshell.data.account.LiveCommentsRead
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FOLLOWTHREAD02: an open thread's Live through the real loader and Room: the thread's New read
 * brings new top-level comments, the community's stream brings replies anywhere in the thread.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FollowThread02LiveReadTest {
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
    private val database = Room.inMemoryDatabaseBuilder(application, SubshellCacheDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val cache = RoomSubshellCacheStore(database, clock = MutableCacheClock(1_000L))
    private val noNetwork = Call.Factory { error("no request in this test") }
    private val asked = mutableListOf<okhttp3.HttpUrl>()
    private var streamStatus = 200
    private val reddit = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        asked += url
        val stream = url.encodedPath.startsWith("/r/")
        okhttp3.Response.Builder()
            .request(chain.request())
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(if (stream) streamStatus else 200)
            .message("answer")
            .body((if (stream) STREAM else THREAD).toResponseBody("application/json".toMediaType()))
            .build()
    }.build()
    private lateinit var loader: RedditCommentLoader

    @Before
    fun signedIn() = runBlocking {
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
                tokens = OAuthTokenSet("access", "refresh", "bearer", RedditOAuth.coreReadScopes.joinToString(" "), Long.MAX_VALUE),
                identity = AuthAccountIdentity(providerAccountId = "t2me", username = "me"),
                clientMode = configuration.clientMode,
                clientIdFingerprint = configuration.clientIdFingerprint,
            ),
        )
        val coordinator = AuthAccountSessionCoordinator(
            configuration = configuration,
            store = store,
            tokenClient = OAuthTokenEndpointClient(callFactory = noNetwork, configuration = configuration, userAgent = "subshell-test/1.0"),
            identityClient = OAuthAccountIdentityClient { error("no network in this test") },
            localFixtureUsernames = listOf("subshell"),
            storageDispatcher = Dispatchers.Unconfined,
        )
        coordinator.hydratedSnapshot()
        loader = RedditCommentLoader(
            callFactory = reddit,
            endpoint = NetworkEndpoint.https("https://oauth.reddit.test/"),
            userAgent = "subshell-test",
            configuration = configuration,
            cacheStore = cache,
            accountCoordinator = coordinator,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @After
    fun close() {
        cache.close()
    }

    private fun key(sort: RedditCommentSort) = live03CommentCacheKey(accountId, "abc", sort)

    private fun comment(id: String, body: String) = Comment(
        id = id,
        author = "me",
        age = "1h",
        body = body,
        score = 1,
        depth = 0,
        accent = 0L,
    )

    private suspend fun read() = loader.readLiveComments(accountId, "t3_abc", "r/space")

    @Test
    fun theThreadAndTheCommunitysStreamAreReadTogether() = runBlocking {
        val read = read() as LiveCommentsRead.Loaded

        // The comment both answers hold is there once; another post's comment is not.
        assertEquals(listOf("t1_d", "t1_e"), read.comments.map(Comment::id))
        assertEquals(listOf("t3_abc", "t1_a"), read.comments.map(Comment::parentId))
        assertEquals(listOf("/comments/abc", "/r/space/comments"), asked.map { it.encodedPath })
        assertEquals("new", asked.first().queryParameter("sort"))
    }

    @Test
    fun aRateLimitOnEitherReadSaysSo() = runBlocking {
        streamStatus = 429
        assertEquals(LiveCommentsRead.Failed(rateLimited = true), read())
    }

    @Test
    fun aRefusedStreamStillBringsTheTopLevelComments() = runBlocking {
        streamStatus = 403
        assertEquals(listOf("t1_d"), (read() as LiveCommentsRead.Loaded).comments.map(Comment::id))
    }

    @Test
    fun newCommentsAreStoredUnderTheirParentsAndTheRestIsLeftAlone() = runBlocking {
        val shown = comment("t1_a", "first").copy(vote = 1, children = listOf(comment("t1_b", "older reply").copy(depth = 1, parentId = "t1_a")))
        cache.cacheComments(key(RedditCommentSort.NEW), listOf(shown))
        val stored = cache.allComments(key(RedditCommentSort.NEW))

        val added = listOf(
            // Out of order: the reply to a new comment comes before it.
            comment("t1_f", "reply to new").copy(parentId = "t1_d"),
            comment("t1_d", "new").copy(parentId = "t3_abc"),
            comment("t1_e", "new reply").copy(parentId = "t1_a"),
            comment("t1_a", "read again").copy(parentId = "t3_abc"),
            comment("t1_g", "parent not loaded").copy(parentId = "t1_zz"),
        )
        assertTrue(loader.mergeLiveComments(accountId, "abc", added))

        val thread = cache.allComments(key(RedditCommentSort.NEW))
        assertEquals(listOf("t1_d", "t1_a"), thread.map(Comment::id))
        assertEquals(listOf("t1_f"), thread[0].children.map(Comment::id))
        assertEquals(listOf("t1_e", "t1_b"), thread[1].children.map(Comment::id))
        assertEquals(listOf(1, 1), thread[1].children.map(Comment::depth))
        assertEquals(stored.single().body to 1, thread[1].body to thread[1].vote)
        assertTrue(cache.allComments(key(RedditCommentSort.BEST)).isEmpty())
    }

    @Test
    fun anotherAccountsThreadIsNotWritten() = runBlocking {
        assertEquals(false, loader.mergeLiveComments("reddit:other", "abc", listOf(comment("t1_d", "new").copy(parentId = "t3_abc"))))
    }

    private companion object {
        const val THREAD = """[{"data":{"children":[{"kind":"t3","data":{"id":"abc","name":"t3_abc"}}]}},
            {"data":{"children":[
              {"kind":"t1","data":{"id":"d","name":"t1_d","author":"ann","body":"new","parent_id":"t3_abc","link_id":"t3_abc"}},
              {"kind":"more","data":{"id":"m","name":"t1_m","parent_id":"t3_abc","count":4,"children":["x"]}}]}}]"""
        const val STREAM = """{"data":{"children":[
              {"kind":"t1","data":{"id":"q","name":"t1_q","author":"eve","body":"elsewhere","parent_id":"t3_zz","link_id":"t3_zz"}},
              {"kind":"t1","data":{"id":"e","name":"t1_e","author":"bob","body":"reply","parent_id":"t1_a","link_id":"t3_abc"}},
              {"kind":"t1","data":{"id":"d","name":"t1_d","author":"ann","body":"new","parent_id":"t3_abc","link_id":"t3_abc"}}]}}"""
    }

    private class IdentityCipher : AuthCipher {
        override fun encrypt(plaintext: ByteArray): ByteArray = plaintext
        override fun decrypt(envelope: ByteArray): ByteArray = envelope
        override fun deleteKey() = Unit
    }
}
