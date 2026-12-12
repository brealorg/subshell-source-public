package io.github.brealorg.subshell.data.cache

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.network.NetworkPage
import io.github.brealorg.subshell.data.RepositoryLoadOperation
import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.RepositoryQueryKey
import io.github.brealorg.subshell.data.auth.live03CommentCacheKey
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** OFFLINENIGHT01: the copies saved for offline reading, apart from the ordinary cache. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflineNight01StoreTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val clock = MutableCacheClock(1_000L)
    private val database = Room.inMemoryDatabaseBuilder(context, SubshellCacheDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val cache = RoomSubshellCacheStore(database, clock = clock, maxQueryCount = 2, maxCommentThreads = 1)
    private val home = offlineCopyQueryKey(ACCOUNT, "home")

    @After
    fun close() = cache.close()

    @Test
    fun tonightsPostsComeFirstAndYesterdaysStayUntilTheyRunOut() {
        save(home, at = 100L, keepSince = 0L, "a", "b", "c")
        save(home, at = 200L, keepSince = 50L, "d", "b")

        assertEquals(listOf("d", "b", "a", "c"), ids(home))
        assertEquals(200L, cache.offlineCopy(home)?.savedAtEpochMs)

        // b was saved again at 200 and stays; a and c were last saved at 100.
        cache.expireOfflineCopies(ACCOUNT, keepSince = 150L)

        assertEquals(listOf("d", "b"), ids(home))
        assertEquals(200L, cache.offlineCopy(home)?.savedAtEpochMs)
    }

    @Test
    fun aNightTakesOutWhatHasRunOut() {
        save(home, at = 100L, keepSince = 0L, "a")
        save(home, at = 200L, keepSince = 150L, "b")

        assertEquals(listOf("b"), ids(home))
    }

    @Test
    fun aNightThatBroughtNothingLeavesTheCopy() {
        save(home, at = 100L, keepSince = 0L, "a")
        save(home, at = 900L, keepSince = 800L)

        assertEquals(listOf("a"), ids(home))
        assertEquals(100L, cache.offlineCopy(home)?.savedAtEpochMs)
    }

    @Test
    fun aCopyThatRanOutIsGone() {
        save(home, at = 100L, keepSince = 0L, "a")
        cache.expireOfflineCopies(ACCOUNT, keepSince = 101L)

        assertNull(cache.offlineCopy(home))
        assertEquals(0, cache.diagnostics().postCount)
    }

    @Test
    fun ordinaryFeedsNeitherPushOutACopyNorArePushedOutByIt() {
        save(home, at = 100L, keepSince = 0L, "a")
        save(offlineCopyQueryKey(ACCOUNT, "r/kotlin"), at = 100L, keepSince = 0L, "k")
        // The limit is two ordinary feeds.
        listOf("one", "two", "three").forEachIndexed { step, name ->
            clock.epochMs = 2_000L + step
            feed(name, "$name-post")
        }

        assertEquals(listOf("a"), ids(home))
        assertEquals(listOf("k"), ids(offlineCopyQueryKey(ACCOUNT, "r/kotlin")))
        assertNull(cache.queryMetadata(RepositoryQueryKey("one")))
        assertNotNull(cache.queryMetadata(RepositoryQueryKey("two")))
        assertNotNull(cache.queryMetadata(RepositoryQueryKey("three")))
    }

    @Test
    fun theCommentsOfAKeptPostOutliveTheThreadLimitUntilThePostGoes() {
        save(home, at = 100L, keepSince = 0L, "a")
        thread("a", at = 1_000L)
        thread("x", at = 2_000L)
        thread("y", at = 3_000L)

        // The limit of one thread is for the reader's own.
        assertEquals(1, comments("a").size)
        assertTrue(comments("x").isEmpty())
        assertEquals(1, comments("y").size)

        cache.removeOfflineCopy(home)

        assertNull(cache.offlineCopy(home))
        assertTrue(comments("a").isEmpty())
        assertEquals(1, comments("y").size)
    }

    @Test
    fun removingOneSourceKeepsWhatAnotherHolds() {
        val kotlin = offlineCopyQueryKey(ACCOUNT, "r/kotlin")
        save(home, at = 100L, keepSince = 0L, "a", "shared")
        save(kotlin, at = 100L, keepSince = 0L, "shared")

        cache.removeOfflineCopy(home)

        assertEquals(listOf("shared"), ids(kotlin))
        assertEquals(1, cache.diagnostics().postCount)
    }

    @Test
    fun logoutTakesOnlyThatAccountsCopies() {
        val other = offlineCopyQueryKey("t2_other", "home")
        save(home, at = 100L, keepSince = 0L, "a")
        save(other, at = 100L, keepSince = 0L, "b")

        cache.removeAccount(ACCOUNT)

        assertNull(cache.offlineCopy(home))
        assertEquals(listOf("b"), ids(other))
        // Nothing of the gone account may still hold a thread back from the limit.
        thread("a", at = 1_000L)
        thread("y", at = 2_000L)
        assertTrue(comments("a").isEmpty())
    }

    @Test
    fun removeAllAndADeletedPostReachTheCopies() {
        val kotlin = offlineCopyQueryKey(ACCOUNT, "r/kotlin")
        save(home, at = 100L, keepSince = 0L, "a", "b")
        save(kotlin, at = 100L, keepSince = 0L, "k")

        cache.removeDeletedPost("t3_a")
        assertEquals(listOf("b"), ids(home))
        // Its comments are no longer held back from the limit.
        thread("a", at = 1_000L)
        thread("y", at = 2_000L)
        assertTrue(comments("a").isEmpty())
        // A later night does not bring the place of the deleted post back.
        save(home, at = 200L, keepSince = 0L, "c")
        assertEquals(listOf("c", "b"), ids(home))

        cache.removeOfflineCopies(ACCOUNT)
        assertNull(cache.offlineCopy(home))
        assertNull(cache.offlineCopy(kotlin))
    }

    @Test
    fun aCacheOnSchemaSixMigratesAndKeepsItsRows() {
        val name = "cache-schema-six-test.db"
        SubshellCacheDatabase.open(context, name).apply {
            openHelper.writableDatabase.query("SELECT 1").close()
            close()
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.execSQL("INSERT INTO cached_live_inbox_lists VALUES ('acct', NULL, 1, 1)")
            raw.execSQL("DROP TABLE offline_kept_posts")
            raw.version = 6
        }
        val store = RoomSubshellCacheStore(SubshellCacheDatabase.open(context, name), clock = clock)
        try {
            store.saveOfflineCopy(home, listOf(post("a")), 1L, 0L) { it }
            assertEquals(listOf("a"), store.offlineCopy(home)?.posts?.map(Post::id))
            assertNotNull(store.liveInboxSnapshot("acct"))
        } finally {
            store.close()
        }
    }

    private fun save(key: RepositoryQueryKey, at: Long, keepSince: Long, vararg ids: String) =
        cache.saveOfflineCopy(key, ids.map(::post), at, keepSince) { id -> live03CommentCacheKey(ACCOUNT, id) }

    private fun ids(key: RepositoryQueryKey) = cache.offlineCopy(key)?.posts?.map(Post::id)

    private fun feed(name: String, vararg ids: String) {
        cache.writeNetworkPostPage(
            RepositoryPageRequest(queryKey = RepositoryQueryKey(name), operation = RepositoryLoadOperation.REFRESH),
            NetworkPage(ids.map(::post), null),
            clock.epochMs,
        )
    }

    private fun thread(id: String, at: Long) {
        clock.epochMs = at
        cache.cacheComments(
            live03CommentCacheKey(ACCOUNT, id),
            listOf(Comment(id = "t1_$id", author = "me", age = "1h", body = "hi", score = 1, depth = 0, accent = 0L)),
        )
    }

    private fun comments(id: String) = cache.allComments(live03CommentCacheKey(ACCOUNT, id))

    private fun post(id: String) = Post(
        id = id, community = "kotlin", author = "someone", age = "1h", title = "Title $id",
        score = 1, comments = 1, kind = PostKind.TEXT,
    )

    private companion object {
        const val ACCOUNT = "t2_me"
    }
}
