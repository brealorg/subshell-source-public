package io.github.brealorg.subshell.data

import io.github.brealorg.subshell.data.auth.AuthAccountIdentity
import io.github.brealorg.subshell.data.auth.AuthProfileHistoryCapability
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditSavedHistoryResult
import io.github.brealorg.subshell.data.auth.OAuthClientMode
import io.github.brealorg.subshell.data.auth.OAuthProvider
import io.github.brealorg.subshell.data.auth.OAuthTokenSet
import io.github.brealorg.subshell.data.auth.StoredOAuthSession
import io.github.brealorg.subshell.data.auth.reddit.RedditSavedHistoryLoader
import io.github.brealorg.subshell.data.cache.RedditSavedHistoryCacheStore
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SAVEDAUDIT01_A_GONE_CURSOR_DOES_NOT_END_THE_LIST_V1 (saved/history review, 2026-12-01). */
class SavedAudit01LoaderTest {
    private val account = "reddit:redreader_compatibility:writer"
    private val user = "writer"

    private fun post(id: String) = RedditSavedHistoryItem.PostItem(
        Post(id = "t3_$id", community = "kotlin", author = "a", age = "1h", title = id, score = 1, comments = 0, kind = PostKind.TEXT),
    )

    private fun listing(after: String?, vararg ids: String): String {
        val children = ids.joinToString(",") { id ->
            """{"kind":"t3","data":{"id":"$id","name":"t3_$id","title":"$id","subreddit":"kotlin","author":"a","score":1,"num_comments":0,"permalink":"/r/kotlin/comments/$id/t/","created_utc":1}}"""
        }
        val cursor = after?.let { "\"$it\"" } ?: "null"
        return """{"kind":"Listing","data":{"after":$cursor,"children":[$children]}}"""
    }

    @Test
    fun anUnsavedLastItemDoesNotEndTheList() = runBlocking {
        val asked = mutableListOf<String?>()
        val store = RedditSavedHistoryCacheStore(Files.createTempDirectory("saved-gone").toFile())
        store.replace(redditMixedSavedHistoryQueryKey(account, user), listOf(post("p1"), post("p2"), post("p3")), "t3_p3")
        val loader = RedditSavedHistoryLoader(
            callFactory = OkHttpClient.Builder().addInterceptor { chain ->
                val after = chain.request().url.queryParameter("after")
                asked += after
                // p3 was unsaved: after it Reddit answers an empty last page; after p2 the list goes on.
                val body = when (after) {
                    "t3_p3" -> listing(null)
                    "t3_p2" -> listing("t3_p4", "p4")
                    else -> listing(null)
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("ok")
                    .body(body.toResponseBody("application/json".toMediaType())).build()
            }.build(),
            endpoint = NetworkEndpoint.https("https://oauth.reddit.test/"),
            userAgent = "subshell-test",
            cacheStore = store,
            capability = object : AuthProfileHistoryCapability {
                override suspend fun ensureAuthorized(accountStableId: String): AuthSessionResult =
                    AuthSessionResult.Authenticated(
                        StoredOAuthSession(
                            provider = OAuthProvider.REDDIT,
                            tokens = OAuthTokenSet("token", null, "bearer", "history", Long.MAX_VALUE),
                            identity = AuthAccountIdentity("me", "me"),
                            clientMode = OAuthClientMode.REDREADER_COMPATIBILITY,
                        ),
                    )
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val result = loader.append(account, user, after = "t3_p3")

        assertTrue("$result", result is AuthenticatedRedditSavedHistoryResult.Loaded)
        val loaded = result as AuthenticatedRedditSavedHistoryResult.Loaded
        assertEquals(listOf("t3_p3", "t3_p2"), asked)
        assertTrue(loaded.snapshot.items.map { it.fullname }.contains("t3_p4"))
        assertEquals("t3_p4", loaded.snapshot.nextCursor)
    }
}
