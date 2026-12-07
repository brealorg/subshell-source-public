package io.github.brealorg.subshell.data.cache

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.RepositoryLoadOperation
import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.RepositoryQueryKey
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.network.NetworkPage
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SECHARDEN06_A_PLAIN_ROW_IS_REFUSED_AFTER_THE_SWEEP_V1: a value without a sealed prefix in a sealed
 * cache place was read as plain text (an older build's row, to be sealed by the sweep), so a plain
 * row written into the database could stand in for a sealed one. Once the sweep has sealed every
 * such row a marker is written, and from then on a plain value there is a cache miss. Public rows
 * stay plain and readable; before the marker nothing changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecHarden06StorageTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val database = Room.inMemoryDatabaseBuilder(context, SubshellCacheDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val clock = MutableCacheClock(1_000L)
    private val account = "reddit:me"
    private val items = SampleData.inbox.take(2).map { it.copy(unread = true) }
    private val communities = SampleData.communities.take(2)
    private val home = RepositoryQueryKey("account|authenticated|reddit:me|live02|home|best")
    private val publicFeed = RepositoryQueryKey("community|r/test|hot")
    private val stores = mutableListOf<RoomSubshellCacheStore>()
    private val marker by lazy { File(folder.root, SubshellCacheDatabase.SEALED_ROWS_MARKER_FILE) }

    private fun store(seal: CachePayloadSeal, sweepDelayMs: Long = 60_000L): RoomSubshellCacheStore {
        database.payloadSeal = seal
        database.sealedRowsMarker = marker
        return RoomSubshellCacheStore(
            database,
            clock = clock,
            ownsDatabase = false,
            legacySweepDelayMs = sweepDelayMs,
            legacySweepGapMs = 0L,
        ).also(stores::add)
    }

    @After
    fun close() {
        stores.forEach(RoomSubshellCacheStore::close)
        database.close()
    }

    private fun realSeal(failToSeal: Boolean = false) =
        CipherCachePayloadSeal(SoftwareAesCipher(keyByte = 1, failToSeal = failToSeal))

    private fun post(id: String) = Post(
        id = id,
        community = "r/test",
        author = "someone",
        age = "1h",
        title = "Title $id",
        score = 1,
        comments = 0,
        kind = PostKind.TEXT,
    )

    private fun write(cache: RoomSubshellCacheStore, key: RepositoryQueryKey, posts: List<Post>) =
        cache.writeNetworkPostPage(
            RepositoryPageRequest(cursor = null, limit = 25, queryKey = key, operation = RepositoryLoadOperation.INITIAL),
            NetworkPage(posts, "c1"),
            receivedAtEpochMs = clock.epochMs,
        )

    /** What an older build left: every private row in plain text. */
    private fun writePlainRows(cache: RoomSubshellCacheStore) {
        cache.cacheInbox(items)
        cache.replaceLiveInboxSnapshot(account, items, nextCursor = null)
        cache.replaceSubscriptionSnapshot(account, communities)
        write(cache, home, listOf(post("t3_mine")))
        write(cache, publicFeed, listOf(post("t3_public")))
    }

    private fun sql(statement: String, vararg args: Any) =
        database.openHelper.writableDatabase.execSQL(statement, args)

    /** Puts a plain row where a sealed one is, as someone writing into the database file would. */
    private fun forgePlainRows() {
        val item = items.first()
        sql("UPDATE cached_inbox SET payload = ? WHERE item_id = ?", SubshellCacheCodec.encodeInboxItem(item), item.id)
        sql("UPDATE cached_live_inbox_entries SET payload = ?", SubshellCacheCodec.encodeInboxItem(item))
        sql("UPDATE cached_subscriptions SET payload = ?", SubshellCacheCodec.encodeCommunity(communities.first()))
        sql("UPDATE cached_posts SET payload = ? WHERE post_id LIKE '%|post|%'", SubshellCacheCodec.encodePost(post("t3_mine")))
    }

    @Test
    fun beforeTheSweepHasFinishedAPlainRowIsReadAsBefore() {
        val cache = store(CachePayloadSeal.Plain)
        writePlainRows(cache)
        database.payloadSeal = realSeal()

        assertFalse(marker.exists())
        assertEquals(items.first().id, cache.inboxItem(items.first().id)?.id)
        assertEquals(items.map { it.id }, cache.liveInboxSnapshot(account)?.items?.map { it.id })
        assertNotNull(cache.subscriptionSnapshot(account))
        assertEquals("t3_mine", cache.postForAccount("t3_mine", account)?.id)
    }

    @Test
    fun afterAFinishedSweepAPlainRowInASealedPlaceIsACacheMiss() {
        val cache = store(CachePayloadSeal.Plain)
        writePlainRows(cache)
        database.payloadSeal = realSeal()

        assertTrue(cache.sealLegacyPayloads() > 0)
        assertTrue("the finished sweep is recorded", marker.isFile)
        // The sealed rows still read.
        assertEquals(items.first().id, cache.inboxItem(items.first().id)?.id)
        assertEquals("t3_mine", cache.postForAccount("t3_mine", account)?.id)

        forgePlainRows()

        assertNull(cache.inboxItem(items.first().id))
        assertNull(cache.liveInboxSnapshot(account))
        assertNull(cache.subscriptionSnapshot(account))
        assertNull(cache.readPostFeedSnapshot(home))
        assertNull(cache.postForAccount("t3_mine", account))
        // A public row is plain on purpose and stays readable.
        assertEquals("t3_public", cache.post("t3_public")?.id)
        assertNotNull(cache.readPostFeedSnapshot(publicFeed))
    }

    @Test
    fun aNewStoreFindsTheMarkerAndRefusesAPlainRowAtOnce() {
        val writer = store(realSeal())
        writer.cacheInbox(items)
        marker.writeText("sealed\n")
        forgePlainRows()

        val reader = store(realSeal())

        assertNull(reader.inboxItem(items.first().id))
    }

    @Test
    fun aRowTheSealCouldNotSealKeepsTheMarkerAwayAndStaysReadable() {
        val cache = store(CachePayloadSeal.Plain)
        writePlainRows(cache)
        database.payloadSeal = realSeal(failToSeal = true)

        cache.sealLegacyPayloads()

        assertFalse("rows are still plain, so the sweep has not finished", marker.exists())
        assertEquals(items.first().id, cache.inboxItem(items.first().id)?.id)
        assertEquals("t3_mine", cache.postForAccount("t3_mine", account)?.id)
    }

    @Test
    fun theBackgroundSweepRecordsTheMarkerWhenNothingIsLeft() {
        val cache = store(CachePayloadSeal.Plain)
        writePlainRows(cache)
        cache.close()
        store(realSeal(), sweepDelayMs = 0L)

        val deadline = System.currentTimeMillis() + 10_000L
        while (!marker.isFile && System.currentTimeMillis() < deadline) Thread.sleep(20L)

        assertTrue("the background sweep wrote the marker", marker.isFile)
        val sealedPayloads = database.openHelper.readableDatabase
            .query("SELECT payload FROM cached_inbox UNION ALL SELECT payload FROM cached_subscriptions")
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        assertTrue(sealedPayloads.all(CachePayloadSeal::isSealed))
    }

    @Test
    fun aPlainSealNeverWritesTheMarker() {
        val cache = store(CachePayloadSeal.Plain)
        writePlainRows(cache)

        cache.sealLegacyPayloads()

        assertFalse(marker.exists())
        assertEquals(items.first().id, cache.inboxItem(items.first().id)?.id)
    }
}
