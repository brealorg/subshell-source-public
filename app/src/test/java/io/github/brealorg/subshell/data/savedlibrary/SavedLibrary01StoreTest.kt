package io.github.brealorg.subshell.data.savedlibrary

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.EnvelopeCachePayloadSeal
import io.github.brealorg.subshell.data.cache.SoftwareGcmCipher
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SAVEDLIBRARY01_EACH_ROW_IS_SEALED_FOR_ITS_ACCOUNT_V1, with real AES and no Keystore. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SavedLibrary01StoreTest {
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        SavedLibraryDatabase::class.java,
    ).allowMainThreadQueries().build()
    private val cipher = ByteArray(32) { it.toByte() }.let { bytes -> SoftwareGcmCipher { bytes } }
    private val seal: CachePayloadSeal = EnvelopeCachePayloadSeal(cipher, cipher)
    private val me = "reddit:me"

    @After
    fun close() = database.close()

    /** A new store over the same file: what a restart sees. */
    private fun store(with: CachePayloadSeal = seal) = SavedLibraryStore({ database }, with)

    private fun payloads(): List<String> = database.query("SELECT payload FROM saved_library_rows ORDER BY type, position", null).use { rows ->
        buildList { while (rows.moveToNext()) add(rows.getString(0)) }
    }

    @Test
    fun aRestartBringsBackItemsFoldersAndOrder(): Unit = runBlocking {
        val written = store().change(me) { start ->
            start.withWholeList(listOf(savedPost("a"), savedComment("c", "text", "title", nsfw = true), savedPost("b")), 7L)
                .withNewFolder("f", "Recipes")!!
                .withInFolder("t1_c", "f", true)
                .withSaved(savedPost("newest"))
                .withDeletedOnReddit("t3_b")
        }
        assertEquals(written, store().load(me))
        assertEquals(listOf("t3_newest", "t3_a", "t1_c", "t3_b"), store().load(me).entries.map { it.fullname })
    }

    @Test
    fun nothingReadableIsStoredAndAnotherAccountsRowDoesNotOpen(): Unit = runBlocking {
        store().change(me) { it.withSaved(savedPost("a", title = "Findable title")).withNewFolder("f", "Recipes")!! }
        assertEquals(2, payloads().size)
        payloads().forEach { stored ->
            assertTrue(stored.startsWith(CachePayloadSeal.ACCOUNT_BOUND_PREFIX))
            assertFalse(stored.contains("Findable") || stored.contains("Recipes") || stored.contains("t3_a"))
        }
        // The same rows under another account's name.
        store().change("reddit:other") { it.withSaved(savedPost("z")) }
        val others = database.query("SELECT account FROM saved_library_rows", null).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }.groupingBy { it }.eachCount().entries.first { it.value == 1 }.key
        database.openHelper.writableDatabase.execSQL("DELETE FROM saved_library_rows WHERE account = '$others'")
        database.openHelper.writableDatabase.execSQL("UPDATE saved_library_rows SET account = '$others'")
        assertEquals(SavedLibrary(), store().load("reddit:other"))
    }

    @Test
    fun aDamagedOrPlainRowCostsOnlyItself(): Unit = runBlocking {
        store().change(me) { it.withWholeList(listOf(savedPost("a"), savedPost("b"), savedPost("c")), 1L) }
        val writable = database.openHelper.writableDatabase
        writable.execSQL("UPDATE saved_library_rows SET payload = 'e3:AAAA' WHERE type = 2 AND position = 0")
        writable.execSQL("UPDATE saved_library_rows SET payload = '{}' WHERE type = 2 AND position = 1")
        val again = store()
        assertEquals(listOf("t3_c"), again.load(me).entries.map { it.fullname })
        // The rows it cannot open are left in the file by a later change.
        again.change(me) { it.withSaved(savedPost("d")) }
        assertEquals(5, payloads().size)
    }

    @Test
    fun aSaveWritesOneRowAgain(): Unit = runBlocking {
        val store = store()
        store.change(me) { it.withWholeList(listOf(savedPost("a"), savedPost("b")), 1L) }
        val before = payloads().toSet()
        store.change(me) { it.withSaved(savedPost("c")) }
        assertEquals(1, (payloads().toSet() - before).size)
        assertEquals(listOf("t3_c", "t3_a", "t3_b"), store().load(me).entries.map { it.fullname })
    }

    @Test
    fun aLogoutTakesOnlyItsOwnAndALateAnswerBringsNothingBack(): Unit = runBlocking {
        val store = store()
        store.change(me) { it.withSaved(savedPost("a")) }
        store.change("reddit:other") { it.withSaved(savedPost("b")) }
        val started = store.generation(me)
        store.forgetAccount(me)
        assertNull(store.change(me, startedAt = started) { it.withSaved(savedPost("late")) })
        assertEquals(SavedLibrary(), store().load(me))
        assertEquals(1, store().load("reddit:other").entries.size)
        assertFalse(me in store.library.value)
    }

    @Test
    fun whatCannotBeSealedChangesNothing(): Unit = runBlocking {
        store().change(me) { it.withSaved(savedPost("a")) }
        val broken = object : CachePayloadSeal by seal {
            override fun sealForAccount(plain: String, place: String, account: String) = CachePayloadSeal.UNAVAILABLE_PREFIX
        }
        val store = store(broken)
        try {
            store.change(me) { it.withNewFolder("f", "Recipes")!!.withInFolder("t3_a", "f", true) }
            fail("A value that cannot be sealed must not count as stored")
        } catch (_: IOException) {
        }
        assertEquals(emptyList<SavedLibraryFolder>(), store.load(me).folders)
        assertEquals(listOf("t3_a"), store().load(me).entries.map { it.fullname })
    }
}
