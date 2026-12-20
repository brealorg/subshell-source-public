package io.github.brealorg.subshell.data.auth.reddit

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.auth.AuthAccountIdentity
import io.github.brealorg.subshell.data.auth.AuthAccountSessionCoordinator
import io.github.brealorg.subshell.data.auth.AuthCipher
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommentResult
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
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.data.account.RedditCommentsUiState
import io.github.brealorg.subshell.data.account.beginSortLoad
import io.github.brealorg.subshell.data.account.withOwnComment
import io.github.brealorg.subshell.data.account.withRedditsCount
import io.github.brealorg.subshell.data.account.withThreadCommentCount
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * THREADCOUNT01_THE_OPEN_THREAD_SHOWS_REDDITS_COMMENT_COUNT_V1 (phone round 2026-12-18): a thread
 * read carries Reddit's comment count for the post, and the open post shows it, not the count it
 * was opened with.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThreadCount01Test {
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
    private val accountId = authenticatedAccountId(OAuthProvider.REDDIT, configuration.clientMode, "t2me")
    private val database = Room.inMemoryDatabaseBuilder(application, SubshellCacheDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val cache = RoomSubshellCacheStore(database, clock = MutableCacheClock(1_000L))
    private val cacheKey = live03CommentCacheKey(accountId, "abc", RedditCommentSort.BEST)

    @After
    fun close() {
        cache.close()
    }


    private val post = Post(
        id = "abc",
        title = "Post",
        community = "kotlin",
        author = "op",
        age = "1h",
        score = 1,
        comments = 5,
        kind = PostKind.TEXT,
    )

    @Test
    fun aThreadReadCarriesRedditsCountForThePost() = runBlocking {
        val result = loader().synchronize(accountId, "abc", RedditCommentSort.BEST)

        result as AuthenticatedRedditCommentResult.Loaded
        assertEquals(1, result.postCommentCount)
    }

    @Test
    fun aRefreshThatKeepsTheOpenedCommentCarriesItToo() = runBlocking {
        val result = loader().synchronizePreservingFocusedTarget(
            accountStableId = accountId,
            postId = "abc",
            sort = RedditCommentSort.BEST,
            focusedCommentId = "t1_c1",
            currentComments = emptyList(),
        )

        result as AuthenticatedRedditCommentResult.Loaded
        assertEquals(1, result.postCommentCount)
    }

    @Test
    fun theOpenPostShowsTheThreadsCount() {
        val thread = RedditCommentsUiState(accountStableId = accountId, postId = "abc", postCommentCount = 0)

        assertEquals(0, post.withThreadCommentCount(thread, accountId).comments)
        assertEquals(5, post.withThreadCommentCount(thread.copy(postCommentCount = null), accountId).comments)
        assertEquals(5, post.withThreadCommentCount(thread.copy(postId = "other"), accountId).comments)
        assertEquals(5, post.withThreadCommentCount(thread, "reddit:redreader_compatibility:t2_other").comments)
    }

    @Test
    fun aCommentTheReaderWroteCountsOneUntilTheNextRead() {
        val thread = RedditCommentsUiState(accountStableId = accountId, postId = "abc", ownCommentIds = setOf("t1_own"))

        assertEquals(6, post.withThreadCommentCount(thread, accountId).comments)
        assertEquals(1, post.withThreadCommentCount(thread.copy(postCommentCount = 0), accountId).comments)
        assertEquals(1, thread.beginSortLoad(accountId, "abc", RedditCommentSort.NEW).ownCommentsSinceCount)
        assertEquals(0, thread.beginSortLoad(accountId, "xyz", RedditCommentSort.NEW).ownCommentsSinceCount)
    }

    /** REVIEW115_AN_OWN_COMMENT_COUNTS_ONCE_V1: a big thread's read has the count, not every comment. */
    @Test
    fun anOwnCommentLeftOutOfABigReadIsNotCountedAgainWhenItsPictureIsReady() {
        val posted = RedditCommentsUiState(accountStableId = accountId, postId = "abc", postCommentCount = 500)
            .withOwnComment("t1_own")
        assertEquals(501, post.withThreadCommentCount(posted, accountId).comments)

        val refreshed = posted.withRedditsCount(501, emptyList()).withOwnComment("t1_own")
        assertEquals(501, post.withThreadCommentCount(refreshed, accountId).comments)
        val again = refreshed.withRedditsCount(501, emptyList()).withOwnComment("t1_own")
        assertEquals(501, post.withThreadCommentCount(again, accountId).comments)
        assertEquals(502, post.withThreadCommentCount(again.withOwnComment("t1_next"), accountId).comments)
    }

    @Test
    fun readingTheSamePostAgainKeepsItsCountUntilRedditAnswers() {
        val thread = RedditCommentsUiState(accountStableId = accountId, postId = "abc", postCommentCount = 3)

        assertEquals(3, thread.beginSortLoad(accountId, "abc", RedditCommentSort.NEW).postCommentCount)
        assertEquals(null, thread.beginSortLoad(accountId, "xyz", RedditCommentSort.NEW).postCommentCount)
    }

    private suspend fun loader(): RedditCommentLoader {
        val store = EncryptedAuthSessionStore(application, cipher = IdentityCipher())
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
        val noToken = OkHttpClient.Builder().addInterceptor { error("no token request in this test") }.build()
        val coordinator = AuthAccountSessionCoordinator(
            configuration = configuration,
            store = store,
            tokenClient = OAuthTokenEndpointClient(callFactory = noToken, configuration = configuration, userAgent = "subshell-test/1.0"),
            identityClient = OAuthAccountIdentityClient { error("no network in this test") },
            localFixtureUsernames = listOf("subshell"),
            storageDispatcher = Dispatchers.Unconfined,
        )
        coordinator.hydratedSnapshot()
        val thread = """[
            {"kind":"Listing","data":{"children":[{"kind":"t3","data":{"id":"abc","name":"t3_abc",
              "title":"Post","subreddit":"kotlin","author":"op","num_comments":1}}]}},
            {"kind":"Listing","data":{"children":[{"kind":"t1","data":{"id":"c1","name":"t1_c1",
              "author":"alice","author_fullname":"t2_alice","body":"hi","parent_id":"t3_abc",
              "link_id":"t3_abc","created_utc":1.0,"depth":0,"score":1}}]}}]"""
        return RedditCommentLoader(
            callFactory = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK")
                    .body(thread.toResponseBody("application/json".toMediaType()))
                    .build()
            }.build(),
            endpoint = NetworkEndpoint.https("https://oauth.reddit.test/"),
            userAgent = "subshell-test",
            configuration = configuration,
            cacheStore = cache,
            accountCoordinator = coordinator,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    private class IdentityCipher : AuthCipher {
        override fun encrypt(plaintext: ByteArray): ByteArray = plaintext
        override fun decrypt(envelope: ByteArray): ByteArray = envelope
        override fun deleteKey() = Unit
    }
}
