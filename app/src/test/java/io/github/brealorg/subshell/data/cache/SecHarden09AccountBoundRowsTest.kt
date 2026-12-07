package io.github.brealorg.subshell.data.cache

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.RepositoryLoadOperation
import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.RepositoryQueryKey
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.network.NetworkPage
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.hiddenCommunityNamesPreferenceKey
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SECHARDEN09_A_ROW_IS_BOUND_TO_ITS_ACCOUNT_V1 / SECHARDEN09_AN_UNBOUND_ROW_IS_REFUSED_AFTER_THE_SWEEP_V1:
 * the rows whose account is known when they are opened (live inbox, joined communities,
 * account-scoped posts) are sealed as e3, the e2 envelope with the account bound in beside the
 * place, so a row moved into another account's place fails its tag. Older rows (e2, e1, plain) read
 * as before until the sweep has made every one of them e3; then a marker is written and an older
 * row in those tables is refused. cached_inbox has no account column and stays e2.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecHarden09AccountBoundRowsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val database = Room.inMemoryDatabaseBuilder(context, SubshellCacheDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val clock = MutableCacheClock(1_000L)
    private val a = "reddit:a"
    private val b = "reddit:b"
    private val items = SampleData.inbox.take(2).map { it.copy(unread = true) }
    private val communities = SampleData.communities.take(2)
    private val homeA = RepositoryQueryKey("account|authenticated|$a|live02|home|best")
    private val homeB = RepositoryQueryKey("account|authenticated|$b|live02|home|best")
    private val stores = mutableListOf<RoomSubshellCacheStore>()
    private val plainMarker by lazy { File(folder.root, SubshellCacheDatabase.SEALED_ROWS_MARKER_FILE) }
    private val accountMarker by lazy { File(folder.root, SubshellCacheDatabase.ACCOUNT_BOUND_ROWS_MARKER_FILE) }

    // One data key, as on the phone: the old e2 seal and the new one share it.
    private val vault by lazy { DataKeyVault(SoftwareAesCipher(keyByte = 1), File(folder.root, "data-key")) }
    private val envelope by lazy { EnvelopeCachePayloadSeal(SoftwareGcmCipher(vault::key), SoftwareAesCipher(keyByte = 1)) }

    /** What 1.0.1 to 1.0.11 wrote: e2 with only the place as associated data. */
    private val olderE2 by lazy { CipherCachePayloadSeal(SoftwareGcmCipher(vault::key), CachePayloadSeal.ENVELOPE_PREFIX) }

    private fun store(seal: CachePayloadSeal): RoomSubshellCacheStore {
        database.payloadSeal = seal
        database.sealedRowsMarker = plainMarker
        database.accountBoundRowsMarker = accountMarker
        return RoomSubshellCacheStore(
            database,
            clock = clock,
            ownsDatabase = false,
            legacySweepDelayMs = 60_000L,
            legacySweepGapMs = 0L,
        ).also(stores::add)
    }

    @After
    fun close() {
        stores.forEach(RoomSubshellCacheStore::close)
        database.close()
    }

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

    private fun writePosts(cache: RoomSubshellCacheStore, key: RepositoryQueryKey, id: String) =
        cache.writeNetworkPostPage(
            RepositoryPageRequest(cursor = null, limit = 25, queryKey = key, operation = RepositoryLoadOperation.INITIAL),
            NetworkPage(listOf(post(id)), "c1"),
            receivedAtEpochMs = clock.epochMs,
        )

    private fun writeRows(cache: RoomSubshellCacheStore, account: String = a, home: RepositoryQueryKey = homeA) {
        cache.cacheInbox(items)
        cache.replaceLiveInboxSnapshot(account, items, nextCursor = null)
        cache.replaceSubscriptionSnapshot(account, communities)
        writePosts(cache, home, "t3_mine")
    }

    private fun payloads(sql: String): List<String> =
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }

    private fun accountTablePayloads(): List<String> =
        payloads("SELECT payload FROM cached_live_inbox_entries") +
            payloads("SELECT payload FROM cached_subscriptions") +
            payloads("SELECT payload FROM cached_posts WHERE post_id LIKE '%|post|%'")

    private fun sql(statement: String, vararg args: Any) =
        database.openHelper.writableDatabase.execSQL(statement, args)

    private fun assertEveryAccountRowReads(cache: RoomSubshellCacheStore, account: String = a) {
        assertEquals(items.map { it.id }, cache.liveInboxSnapshot(account)?.items?.map { it.id })
        assertEquals(communities.map { it.id }, cache.subscriptionSnapshot(account)?.communities?.map { it.id })
        assertEquals("t3_mine", cache.postForAccount("t3_mine", account)?.id)
    }

    @Test
    fun rowsWhoseAccountIsKnownAreWrittenE3AndTheOldInboxTableStaysE2() {
        val cache = store(envelope)
        writeRows(cache)

        val accountRows = accountTablePayloads()
        assertEquals(items.size + communities.size + 1, accountRows.size)
        assertTrue(accountRows.all { it.startsWith(CachePayloadSeal.ACCOUNT_BOUND_PREFIX) })
        assertTrue(payloads("SELECT payload FROM cached_inbox").all { it.startsWith(CachePayloadSeal.ENVELOPE_PREFIX) })
        assertEveryAccountRowReads(cache)
        assertEquals(items.first().id, cache.inboxItem(items.first().id)?.id)
    }

    @Test
    fun anE3RowMovedIntoAnotherAccountsPlaceFailsItsTag() {
        val cache = store(envelope)
        writeRows(cache, a, homeA)
        writeRows(cache, b, homeB)

        sql(
            "UPDATE cached_subscriptions SET payload = (SELECT payload FROM cached_subscriptions s WHERE s.account_stable_id = ? AND s.community_id = cached_subscriptions.community_id) WHERE account_stable_id = ?",
            a,
            b,
        )
        sql(
            "UPDATE cached_live_inbox_entries SET payload = (SELECT payload FROM cached_live_inbox_entries e WHERE e.account_stable_id = ? AND e.item_id = cached_live_inbox_entries.item_id) WHERE account_stable_id = ?",
            a,
            b,
        )
        val aPostRow = accountScopedPostRowKeyFor(homeA)
        val bPostRow = accountScopedPostRowKeyFor(homeB)
        sql("UPDATE cached_posts SET payload = (SELECT payload FROM cached_posts p WHERE p.post_id = ?) WHERE post_id = ?", aPostRow, bPostRow)

        assertFalse("no marker: the tag alone refuses it", accountMarker.exists())
        assertNull(cache.subscriptionSnapshot(b))
        assertNull(cache.liveInboxSnapshot(b))
        assertNull(cache.postForAccount("t3_mine", b))
        assertEveryAccountRowReads(cache, a)
    }

    @Test
    fun olderE2RowsReadUntilTheSweepMakesThemE3AndRecordsIt() {
        val older = store(olderE2)
        writeRows(older)
        assertTrue(accountTablePayloads().all { it.startsWith(CachePayloadSeal.ENVELOPE_PREFIX) })
        older.close()

        val cache = store(envelope)
        assertEveryAccountRowReads(cache)
        assertFalse(accountMarker.exists())

        assertTrue(cache.sealLegacyPayloads() >= items.size + communities.size + 1)

        assertTrue(accountTablePayloads().all { it.startsWith(CachePayloadSeal.ACCOUNT_BOUND_PREFIX) })
        assertTrue("every account row bound is recorded", accountMarker.isFile)
        assertTrue("no plain row left either", plainMarker.isFile)
        assertEveryAccountRowReads(cache)
        assertEquals(items.first().id, cache.inboxItem(items.first().id)?.id)
    }

    @Test
    fun afterTheMarkerAnOlderRowInAnAccountTableIsACacheMiss() {
        val older = store(olderE2)
        writeRows(older)
        val e2Subscriptions = payloads("SELECT payload FROM cached_subscriptions ORDER BY position")
        val e2Live = payloads("SELECT payload FROM cached_live_inbox_entries ORDER BY position")
        val e2Post = payloads("SELECT payload FROM cached_posts WHERE post_id LIKE '%|post|%'").single()
        older.close()
        val cache = store(envelope)
        cache.sealLegacyPayloads()
        assertTrue(accountMarker.isFile)

        // The older (e2, place only) rows put back, as someone writing into the database could.
        sql("UPDATE cached_subscriptions SET payload = ? WHERE position = 0", e2Subscriptions[0])
        sql("UPDATE cached_live_inbox_entries SET payload = ? WHERE position = 0", e2Live[0])
        sql("UPDATE cached_posts SET payload = ? WHERE post_id LIKE '%|post|%'", e2Post)

        assertNull(cache.subscriptionSnapshot(a))
        assertNull(cache.liveInboxSnapshot(a))
        assertNull(cache.postForAccount("t3_mine", a))
        // cached_inbox has no account and is not touched by this.
        assertEquals(items.first().id, cache.inboxItem(items.first().id)?.id)
    }

    @Test
    fun aNewStoreFindsTheMarkerAndRefusesAnOlderRowAtOnce() {
        val older = store(olderE2)
        writeRows(older)
        older.close()
        accountMarker.writeText("bound\n")

        val cache = store(envelope)

        assertNull(cache.subscriptionSnapshot(a))
    }

    @Test
    fun aRowThatCouldNotBeBoundKeepsTheMarkerAwayAndStillReads() {
        val older = store(olderE2)
        writeRows(older)
        older.close()
        val cache = store(CannotBindSeal(envelope))

        cache.sealLegacyPayloads()

        assertFalse(accountMarker.exists())
        assertFalse("the plain marker waits for the account tables too", plainMarker.exists())
        assertTrue(accountTablePayloads().all { it.startsWith(CachePayloadSeal.ENVELOPE_PREFIX) })
        assertEveryAccountRowReads(cache)
    }

    @Test
    fun aSealThatBindsNoAccountNeverWritesTheAccountMarker() {
        val cache = store(CipherCachePayloadSeal(SoftwareAesCipher(keyByte = 1)))
        writeRows(cache)

        cache.sealLegacyPayloads()

        assertFalse(accountMarker.exists())
        assertTrue(plainMarker.isFile)
        assertEveryAccountRowReads(cache)
    }

    @Test
    fun anE3ValueNeverOpensWithoutItsAccount() {
        val sealed = envelope.sealForAccount("text", CachePayloadSeal.PLACE_SUBSCRIPTION, a)

        assertTrue(sealed.startsWith(CachePayloadSeal.ACCOUNT_BOUND_PREFIX))
        assertEquals("text", envelope.openForAccount(sealed, CachePayloadSeal.PLACE_SUBSCRIPTION, a))
        assertThrows(RuntimeException::class.java) { envelope.openForAccount(sealed, CachePayloadSeal.PLACE_SUBSCRIPTION, b) }
        assertThrows(IllegalArgumentException::class.java) { envelope.open(sealed, CachePayloadSeal.PLACE_SUBSCRIPTION) }
        assertTrue(CachePayloadSeal.isSealed(sealed))
    }

    @Test
    fun anE3TextUnderASealedPreferenceIsNeverReadAsPlainText() {
        val raw = context.getSharedPreferences("secharden09", Context.MODE_PRIVATE)
        val key = hiddenCommunityNamesPreferenceKey(a)
        raw.edit().clear().putString(key, envelope.sealForAccount("T:r/secret", "prefs/$key", a)).commit()

        val prefs = SealedKeysPreferences(raw, { envelope })

        assertNull(prefs.getString(key, null))
        prefs.edit().putString(key, "r/new").commit()
        assertEquals("r/new", prefs.getString(key, null))
        assertNotNull(raw.getString(key, null)?.takeIf { it.startsWith(CachePayloadSeal.ENVELOPE_PREFIX) })
    }

    // SECHARDEN09REVIEW01_A_ROW_WITHOUT_AN_ACCOUNT_LEAVES_THE_SWEEP_V1
    @Test
    fun aRowWithoutAnAccountLeavesTheSweepAndTheMarkersAreWritten() {
        val older = store(olderE2)
        writeRows(older)
        older.close()
        sql("UPDATE cached_subscriptions SET account_stable_id = ''")

        val cache = store(envelope)
        cache.sealLegacyPayloads()

        assertTrue(payloads("SELECT payload FROM cached_subscriptions").all { it.startsWith(CachePayloadSeal.UNAVAILABLE_PREFIX) })
        assertTrue(accountMarker.isFile)
        assertTrue(plainMarker.isFile)
    }

    private fun accountScopedPostRowKeyFor(key: RepositoryQueryKey): String = cachedPostRowKey(key, "t3_mine")

    /** The app's seal on a moment it cannot seal: an account row stays as it is. */
    private class CannotBindSeal(private val inner: CachePayloadSeal) : CachePayloadSeal by inner {
        override fun sealForAccount(plain: String, place: String, account: String): String = CachePayloadSeal.UNAVAILABLE_PREFIX
    }
}
