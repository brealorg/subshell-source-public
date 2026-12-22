package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.data.network.reddit.postThreadAnswer
import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.auth.AuthAccountIdentity
import io.github.brealorg.subshell.data.auth.AuthProfileHistoryCapability
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditProfileCommentTargetResult
import io.github.brealorg.subshell.data.auth.OAuthClientMode
import io.github.brealorg.subshell.data.auth.OAuthProvider
import io.github.brealorg.subshell.data.auth.OAuthTokenSet
import io.github.brealorg.subshell.data.auth.StoredOAuthSession
import io.github.brealorg.subshell.data.cache.RoomSubshellCacheStore
import io.github.brealorg.subshell.data.cache.SubshellCacheDatabase
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * STEP3 (profile01a4b): the post behind a tapped profile comment is read from
 * Reddit with the account's authorization every time — never answered from
 * or written to the cache — and a missing authorization asks for it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Step3ProfileCommentTargetTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val database = Room.inMemoryDatabaseBuilder(context, SubshellCacheDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val cache = RoomSubshellCacheStore(database)
    private val account = "reddit:redreader_compatibility:me"
    private val session = StoredOAuthSession(
        provider = OAuthProvider.REDDIT,
        tokens = OAuthTokenSet("test-token", null, "bearer", "identity read history", Long.MAX_VALUE),
        identity = AuthAccountIdentity("me", "test-user"),
        clientMode = OAuthClientMode.REDREADER_COMPATIBILITY,
    )
    private val requests = mutableListOf<String>()
    private val authorizations = mutableListOf<String>()
    private var status = 200
    private var refusal = "{}"

    private val listing = """
        {"kind":"Listing","data":{"children":[{"kind":"t3","data":{
          "id":"abc","name":"t3_abc","subreddit":"kotlin","author":"someone","title":"The target post",
          "score":1,"num_comments":2,"created_utc":1000,"permalink":"/r/kotlin/comments/abc/the_target_post/"}}]}}
    """.trimIndent().let(::postThreadAnswer)

    @After
    fun close() = database.close()

    private fun loader(answer: () -> AuthSessionResult) = RedditProfileCommentsLoader(
        callFactory = OkHttpClient.Builder().addInterceptor(
            Interceptor { chain ->
                requests += chain.request().url.toString()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message(if (status == 200) "OK" else "Refused")
                    .body((if (status == 200) listing else refusal).toResponseBody("application/json".toMediaType()))
                    .build()
            },
        ).build(),
        endpoint = NetworkEndpoint.https("https://oauth.reddit.test/"),
        userAgent = "subshell-test",
        cacheStore = cache,
        capability = object : AuthProfileHistoryCapability {
            override suspend fun ensureAuthorized(accountStableId: String): AuthSessionResult {
                authorizations += accountStableId
                return answer()
            }
        },
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun theTargetPostIsReadFromRedditEachTimeAndNotCached() = runBlocking {
        val loader = loader { AuthSessionResult.Authenticated(session) }

        val first = loader.resolveTargetPost(account, "t3_abc")
        val second = loader.resolveTargetPost(account, "abc")

        assertEquals("The target post", (first as AuthenticatedRedditProfileCommentTargetResult.Loaded).post.title)
        assertEquals(false, first.fromCache)
        assertEquals("The target post", (second as AuthenticatedRedditProfileCommentTargetResult.Loaded).post.title)
        assertEquals(2, requests.size)
        assertEquals(listOf(account, account), authorizations)
        assertNull(cache.postForAccount("t3_abc", account))
    }

    // REFINE05_A_POST_REDDIT_REFUSES_IS_NOT_A_FAILED_LIST_V1 (review 2026-12-22)
    @Test
    fun aPostRedditRefusesOrDoesNotHaveIsNotFoundNotAFailure() = runBlocking {
        val loader = loader { AuthSessionResult.Authenticated(session) }
        status = 404
        assertEquals(AuthenticatedRedditProfileCommentTargetResult.NotFound, loader.resolveTargetPost(account, "t3_abc"))
        status = 403
        refusal = """{"reason": "private"}"""
        assertEquals(AuthenticatedRedditProfileCommentTargetResult.NotFound, loader.resolveTargetPost(account, "t3_abc"))
        // Review 2026-12-22: a 403 without Reddit's reason (a blocked network, a missing scope) is a failure.
        refusal = "{}"
        val bare = loader.resolveTargetPost(account, "t3_abc")
        assertEquals(
            io.github.brealorg.subshell.data.auth.AuthenticatedRedditProfileCommentsFailureKind.HTTP,
            (bare as AuthenticatedRedditProfileCommentTargetResult.Failed).kind,
        )
        status = 503
        val failed = loader.resolveTargetPost(account, "t3_abc")
        assertEquals(
            io.github.brealorg.subshell.data.auth.AuthenticatedRedditProfileCommentsFailureKind.HTTP,
            (failed as AuthenticatedRedditProfileCommentTargetResult.Failed).kind,
        )
    }

    @Test
    fun aMissingAuthorizationAsksForItWithoutReadingReddit() = runBlocking {
        val loader = loader { AuthSessionResult.ReauthenticationRequired }

        val result = loader.resolveTargetPost(account, "t3_abc")

        assertEquals(AuthenticatedRedditProfileCommentTargetResult.AuthorizationRequired, result)
        assertEquals(emptyList<String>(), requests)
    }
}
