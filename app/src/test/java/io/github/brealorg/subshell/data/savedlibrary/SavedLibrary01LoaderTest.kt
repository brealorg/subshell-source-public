package io.github.brealorg.subshell.data.savedlibrary

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.auth.RedditSavedHistoryRequestCoordinator
import io.github.brealorg.subshell.data.RepositoryLoadOperation
import io.github.brealorg.subshell.data.auth.AuthAccountIdentity
import io.github.brealorg.subshell.data.auth.AuthProfileHistoryCapability
import io.github.brealorg.subshell.data.auth.AuthSessionResult
import io.github.brealorg.subshell.data.auth.OAuthClientMode
import io.github.brealorg.subshell.data.auth.OAuthProvider
import io.github.brealorg.subshell.data.auth.OAuthTokenSet
import io.github.brealorg.subshell.data.auth.StoredOAuthSession
import io.github.brealorg.subshell.data.auth.reddit.RedditSavedHistoryLoader
import io.github.brealorg.subshell.data.auth.reddit.SAVED_WHOLE_LIST_INTERVAL_MILLIS
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.RedditSavedHistoryCacheStore
import io.github.brealorg.subshell.data.network.NetworkEndpoint
import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SAVEDLIBRARY01_THE_WHOLE_LIST_IS_READ_ONCE_A_DAY_V1: Reddit's pages reach the library. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SavedLibrary01LoaderTest {
    private val account = "reddit:redreader_compatibility:writer"
    private val user = "writer"
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        SavedLibraryDatabase::class.java,
    ).allowMainThreadQueries().build()
    private val store = SavedLibraryStore({ database }, CachePayloadSeal.Plain, Dispatchers.Unconfined)
    private var now = 1_000_000_000_000L

    /** Reddit's answer per cursor; null fails with a 500. */
    private var pages: Map<String?, String?> = emptyMap()
    private val asked = mutableListOf<Pair<String?, String?>>()
    /** Reddit's answer per thread path; a missing one fails with a 500. */
    private var threads: Map<String, Pair<Int, String>> = emptyMap()
    private val threadsAsked = mutableListOf<String>()
    private var onRequest: (String?) -> Unit = {}

    @After
    fun close() = database.close()

    private fun listing(after: String?, vararg ids: String): String {
        val children = ids.joinToString(",") { id ->
            if (id.startsWith("c")) {
                """{"kind":"t1","data":{"id":"$id","name":"t1_$id","body":"text","link_id":"t3_p","author":"a","over_18":true,"created_utc":1}}"""
            } else {
                """{"kind":"t3","data":{"id":"$id","name":"t3_$id","title":"$id","subreddit":"kotlin","author":"a","score":1,"num_comments":0,"permalink":"/r/kotlin/comments/$id/t/","created_utc":1}}"""
            }
        }
        val cursor = after?.let { "\"$it\"" } ?: "null"
        return """{"kind":"Listing","data":{"after":$cursor,"children":[$children]}}"""
    }

    private val loader = RedditSavedHistoryLoader(
        callFactory = OkHttpClient.Builder().addInterceptor { chain ->
            val after = chain.request().url.queryParameter("after")
            val thread = chain.request().url.encodedPath.substringAfter("/comments/", "")
            if (thread.isNotEmpty()) {
                threadsAsked += thread
                val (code, body) = threads[thread] ?: (500 to "{}")
                return@addInterceptor Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("answer").body(body.toResponseBody("application/json".toMediaType())).build()
            }
            asked += after to chain.request().url.queryParameter("limit")
            onRequest(after)
            val body = pages[after]
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (body == null) 500 else 200).message("answer")
                .body((body ?: "{}").toResponseBody("application/json".toMediaType())).build()
        }.build(),
        endpoint = NetworkEndpoint.https("https://oauth.reddit.test/"),
        userAgent = "subshell-test",
        cacheStore = RedditSavedHistoryCacheStore(Files.createTempDirectory("saved-library").toFile()),
        capability = object : AuthProfileHistoryCapability {
            override suspend fun ensureAuthorized(accountStableId: String): AuthSessionResult =
                AuthSessionResult.Authenticated(
                    StoredOAuthSession(
                        provider = OAuthProvider.REDDIT,
                        tokens = OAuthTokenSet("access", null, "bearer", "history", Long.MAX_VALUE),
                        identity = AuthAccountIdentity("me", "me"),
                        clientMode = OAuthClientMode.REDREADER_COMPATIBILITY,
                    ),
                )
        },
        ioDispatcher = Dispatchers.Unconfined,
        library = store,
        nowEpochMillis = { now },
    )

    private fun names() = runBlocking { store.load(account).entries.map { it.fullname } }

    private fun known(vararg ids: String) = runBlocking {
        store.change(account) { SavedLibrary(entries = ids.map { SavedLibraryEntry(savedPost(it)) }) }
    }

    @Test
    fun theWholeListIsReadToItsEndAndNotAgainTheSameDay(): Unit = runBlocking {
        pages = mapOf(null to listing("t3_b", "a", "b"), "t3_b" to listing("t1_c1", "c1"), "t1_c1" to listing(null, "d"))
        assertTrue(loader.readWholeListIfDue(account, user))
        assertEquals(listOf(null to "100", "t3_b" to "100", "t1_c1" to "100"), asked)
        assertEquals(listOf("t3_a", "t3_b", "t1_c1", "t3_d"), names())
        assertTrue((store.load(account).entry("t1_c1")!!.item as RedditSavedHistoryItem.CommentItem).nsfw)

        now += SAVED_WHOLE_LIST_INTERVAL_MILLIS - 1
        assertFalse(loader.readWholeListIfDue(account, user))
        assertEquals(3, asked.size)
        now += 1
        assertTrue(loader.readWholeListIfDue(account, user))
    }

    @Test
    fun aListCutShortTakesNothingAway(): Unit = runBlocking {
        known("a", "old1", "old2")
        // The second page fails.
        pages = mapOf(null to listing("t3_b", "a", "b"))
        assertFalse(loader.readWholeListIfDue(account, user))
        assertEquals(listOf("t3_a", "t3_b", "t3_old1", "t3_old2"), names())
        // b was unsaved meanwhile: Reddit answers with an empty last page.
        pages = mapOf(null to listing("t3_b", "a", "b"), "t3_b" to listing(null))
        assertFalse(loader.readWholeListIfDue(account, user))
        assertEquals(4, names().size)
        // Reddit gives the same cursor again.
        pages = mapOf(null to listing("t3_b", "a", "b"), "t3_b" to listing("t3_b", "a"))
        assertFalse(loader.readWholeListIfDue(account, user))
        assertEquals(4, names().size)
    }

    private fun thing(name: String, saved: Boolean, more: String = "") =
        """{"data":{"children":[{"data":{"name":"$name","saved":$saved,"author":"a"$more}}]}}"""

    // SAVEDLIBRARY01_A_MISSING_ITEM_IS_NOT_PROOF_V1
    @Test
    fun whatTheListLeftOutIsAskedAboutBeforeItGoes(): Unit = runBlocking {
        store.change(account) {
            SavedLibrary(
                entries = listOf(
                    savedPost("a"), savedPost("removed"), savedPost("unsaved"), savedComment("c9", "text", "title"),
                    savedPost("private"), savedPost("later"), savedPost("last"),
                ).map { SavedLibraryEntry(it) },
            )
        }
        pages = mapOf(null to listing(null, "a"))
        val none = """{"data":{"children":[]}}"""
        threads = mapOf(
            "removed" to (200 to "[${thing("t3_removed", true)},$none]"),
            "unsaved" to (200 to "[${thing("t3_unsaved", false)},$none]"),
            "p/_/c9" to (200 to "[${thing("t3_p", true)},${thing("t1_c9", false)}]"),
            "private" to (403 to "{}"),
        )
        assertTrue(loader.readWholeListIfDue(account, user))
        assertEquals(listOf("t3_a", "t3_removed", "t3_private", "t3_later", "t3_last"), names())
        // No answer about "later": nobody is asked about "last" until the next whole read.
        assertFalse("last" in threadsAsked)
        val library = store.load(account)
        assertEquals(listOf("t3_removed", "t3_private"), library.entries.filter { !it.listedByReddit }.map { it.fullname })

        threadsAsked.clear()
        now += SAVED_WHOLE_LIST_INTERVAL_MILLIS
        threads = mapOf("later" to (200 to "[${thing("t3_later", false)},$none]"), "last" to (200 to "[${thing("t3_last", false)},$none]"))
        assertTrue(loader.readWholeListIfDue(account, user))
        assertEquals(listOf("later", "last"), threadsAsked)
        assertEquals(listOf("t3_a", "t3_removed", "t3_private"), names())
    }

    @Test
    fun aLogoutWhileTheListIsReadLeavesNothingBehind(): Unit = runBlocking {
        pages = mapOf(null to listing("t3_b", "a", "b"), "t3_b" to listing(null, "c"))
        onRequest = { after -> if (after != null) runBlocking { store.forgetAccount(account) } }
        assertFalse(loader.readWholeListIfDue(account, user))
        assertEquals(emptyList<String>(), names())
    }

    // SAVEDLIBRARYREVIEW01_AN_ITEM_UNSAVED_DURING_A_READ_STAYS_OUT_V1
    @Test
    fun anItemUnsavedWhileTheListIsReadDoesNotComeBack(): Unit = runBlocking {
        pages = mapOf(null to listing("t3_b", "a", "b"), "t3_b" to listing(null, "d"))
        // The reader unsaves b after the first page was read; Reddit settles it.
        onRequest = { after ->
            if (after != null) runBlocking {
                store.noteSettled(account, "t3_b", saved = false)
                val _ = store.change(account) { it.without("t3_b") }
            }
        }
        assertTrue(loader.readWholeListIfDue(account, user))
        assertEquals(listOf("t3_a", "t3_d"), names())

        // Saved again, a later read brings it back.
        store.noteSettled(account, "t3_b", saved = true)
        onRequest = {}
        now += SAVED_WHOLE_LIST_INTERVAL_MILLIS
        assertTrue(loader.readWholeListIfDue(account, user))
        assertEquals(listOf("t3_a", "t3_b", "t3_d"), names())
    }

    @Test
    fun openingSavedBringsItsPageAndThenTheRest(): Unit = runBlocking {
        pages = mapOf(null to listing("t3_b", "a", "b"), "t3_b" to listing(null, "d"))
        val job = Job()
        val coordinator = RedditSavedHistoryRequestCoordinator(CoroutineScope(Dispatchers.Unconfined + job), loader)
        coordinator.update(account, user, RepositoryLoadOperation.REFRESH)
        // The answers come on OkHttp's threads; the second read starts when the first has landed.
        while (true) (job.children.firstOrNull() ?: break).join()
        // The shown list has its first page; the library has everything.
        assertEquals(2, coordinator.uiState.value.items.size)
        assertEquals(listOf("t3_a", "t3_b", "t3_d"), names())
        job.cancel()
    }
}
