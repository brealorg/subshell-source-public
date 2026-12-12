package io.github.brealorg.subshell.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.auth.SavedLibraryController
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import io.github.brealorg.subshell.data.savedlibrary.SavedItemAnswer
import io.github.brealorg.subshell.data.savedlibrary.SavedLibrary
import io.github.brealorg.subshell.data.savedlibrary.SavedLibraryDatabase
import io.github.brealorg.subshell.data.savedlibrary.SavedLibraryStore
import io.github.brealorg.subshell.data.savedlibrary.restoredFrom
import io.github.brealorg.subshell.data.savedlibrary.savedComment
import io.github.brealorg.subshell.data.savedlibrary.savedPost
import io.github.brealorg.subshell.data.savedlibrary.toPortable
import io.github.brealorg.subshell.data.savedlibrary.withInFolder
import io.github.brealorg.subshell.data.savedlibrary.withNewFolder
import io.github.brealorg.subshell.data.savedlibrary.withWholeList
import io.github.brealorg.subshell.ui.SubshellSettings
import io.github.brealorg.subshell.ui.screens.savedLibraryValuesByAccount
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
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

/** SAVEDLIBRARY02_SAVED_LIBRARY_SCHEMA_V12_OPT_IN_V1: the saved library in backups. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SavedLibrary02BackupTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val me = "reddit:Me"
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        SavedLibraryDatabase::class.java,
    ).allowMainThreadQueries().build()
    private val store = SavedLibraryStore({ database }, CachePayloadSeal.Plain, Dispatchers.Unconfined)
    private val job = Job()
    private val controller = SavedLibraryController(
        CoroutineScope(Dispatchers.Unconfined + job), store, mapDispatcher = Dispatchers.Unconfined,
    )

    @After
    fun close() {
        job.cancel()
        database.close()
    }

    private fun item(id: String, vararg folders: String, title: String = id) = PortableSavedItem(
        fullname = "t3_$id", title = title, community = "kotlin", author = "someone",
        permalink = "/r/kotlin/comments/$id/a_title/", folderIds = folders.toList(),
    )

    private fun library(vararg ids: String) = SavedLibrary().withWholeList(ids.map { savedPost(it) }, 1L)
    private fun SavedLibrary.names() = entries.map { it.fullname.removePrefix("t3_") }
    private fun one(library: PortableSavedLibrary) = mapOf(me to library)

    private fun snapshot(saved: Map<String, PortableSavedLibrary>?) = SettingsSnapshot(
        id = "00000000-0000-4000-8000-0000000000c2", name = "SAVEDLIBRARY02", createdAtEpochMillis = 1_000L,
        appVersion = "test", kind = SnapshotKind.MANUAL, deviceId = "device",
        settings = SubshellSettings(), savedLibraryByAccount = saved,
    )

    @Test
    fun aBackupHoldsFoldersTitlesAndLinksButNeverTheText() {
        val saved = SavedLibrary().withWholeList(
            listOf(savedPost("a", title = "Soup", body = "the long text"), savedComment("c", "what they wrote", title = "Bread", nsfw = true)),
            1L,
        ).withNewFolder("f", "Recipes")!!.withInFolder("t1_c", "f", true)
        val encoded = SettingsSnapshotCodec.encode(snapshot(one(saved.toPortable())))
        assertFalse(encoded.contains("the long text"))
        assertFalse(encoded.contains("what they wrote"))
        assertTrue(encoded.contains("https://www.reddit.com/comments/p/_/c/"))

        val read = SettingsSnapshotCodec.decode(encoded).savedLibraryByAccount!!.getValue(me)
        assertEquals(saved.toPortable(), read)
        // On another phone: both are there with what opens them.
        val restored = SavedLibrary().restoredFrom(read)
        assertEquals(listOf("t3_a", "t1_c"), restored.entries.map { it.fullname })
        assertTrue(restored.entries.all { it.fromBackup })
        val comment = restored.entry("t1_c")!!
        assertEquals(setOf("f"), comment.folderIds)
        val content = comment.item as RedditSavedHistoryItem.CommentItem
        assertEquals("p", content.comment.postId)
        assertEquals("Bread", content.comment.postTitle)
        assertTrue(content.nsfw)
    }

    @Test
    fun missingOlderAndCorruptSayNothingAndEmptySaysNoFolders() {
        val encoded = SettingsSnapshotCodec.encode(snapshot(one(PortableSavedLibrary(listOf(PortableSavedFolder("f", "A")), listOf(item("a", "f"))))))
        val current = "\"schemaVersion\": $SETTINGS_BACKUP_SCHEMA_VERSION"
        assertNotNull(SettingsSnapshotCodec.decode(encoded).savedLibraryByAccount)
        assertNull(SettingsSnapshotCodec.decode(encoded.replace(current, "\"schemaVersion\": 11")).savedLibraryByAccount)
        assertFalse(SettingsSnapshotCodec.encode(snapshot(null)).contains("savedLibrary"))
        assertEquals(
            emptyMap<String, Any>(),
            SettingsSnapshotCodec.decode(SettingsSnapshotCodec.encode(snapshot(emptyMap()))).savedLibraryByAccount,
        )
        listOf(
            JsonArray(emptyList()),
            JsonObject(mapOf(me to JsonPrimitive("x"))),
            JsonObject(mapOf(me to JsonObject(mapOf("folders" to JsonPrimitive(1))))),
        ).forEach { corrupt ->
            val text = JsonObject(Json.parseToJsonElement(encoded).jsonObject + ("savedLibrary" to corrupt)).toString()
            assertNull("$corrupt", SettingsSnapshotCodec.decode(text).savedLibraryByAccount)
        }
    }

    @Test
    fun aBackupFileIsNotTrusted() {
        val clean = normalizePortableSavedLibrary(
            PortableSavedLibrary(
                folders = listOf(PortableSavedFolder("f", "  My   folder "), PortableSavedFolder("g", "MY FOLDER"), PortableSavedFolder("", "x")),
                items = listOf(
                    item("a", "f", "gone"),
                    item("a"),
                    item("b").copy(permalink = "https://example.com/r/x/comments/b/"),
                    item("c").copy(permalink = "//example.com/comments/c/"),
                    item("d").copy(fullname = "t5_d"),
                    // A comment whose link does not name its thread cannot be opened.
                    item("e").copy(fullname = "t1_e", permalink = null),
                ),
            ),
        )
        assertEquals(listOf(PortableSavedFolder("f", "My folder")), clean.folders)
        assertEquals(listOf("t3_a", "t3_b", "t3_c"), clean.items.map { it.fullname })
        assertEquals(listOf("f"), clean.items.first().folderIds)
        assertNull(clean.items[1].permalink)
        assertNull(clean.items[2].permalink)
    }

    @Test
    fun aRestoreBringsFoldersAndMissingItemsAndRemovesNothingSaved() {
        val now = library("new", "a", "c").withNewFolder("old", "Old")!!.withInFolder("t3_new", "old", true)
        val backup = PortableSavedLibrary(
            listOf(PortableSavedFolder("f", "Recipes")),
            listOf(item("x"), item("a", "f"), item("b", "f"), item("c")),
        )
        val restored = now.restoredFrom(backup)
        assertEquals(listOf("new", "x", "a", "b", "c"), restored.names())
        assertEquals(listOf("f"), restored.folders.map { it.id })
        assertEquals(emptySet<String>(), restored.entry("t3_new")!!.folderIds)
        assertEquals(setOf("f"), restored.entry("t3_b")!!.folderIds)
        // What is already here keeps its content.
        assertFalse(restored.entry("t3_a")!!.fromBackup)

        // Only folders came back: there is nothing to ask Reddit.
        assertEquals(1L, now.restoredFrom(backup.copy(items = listOf(item("a", "f")))).lastWalkEpochMillis)

        // Reddit's list is due, and then says what is still saved.
        assertNull(restored.lastWalkEpochMillis)
        val walked = restored.withWholeList(listOf("new", "a", "c").map { savedPost(it) }, 2L, mapOf("t3_x" to SavedItemAnswer.UNSAVED))
        assertEquals(listOf("new", "a", "b", "c"), walked.names())
        assertFalse(walked.entry("t3_b")!!.listedByReddit)
        assertFalse(restored.withWholeList(listOf(savedPost("b")), 2L).entry("t3_b")!!.fromBackup)
    }

    @Test
    fun aRestoreOverAFreshLibraryPutsTheOlderSavesBehind() {
        val backup = PortableSavedLibrary(items = listOf(item("x"), item("y")))
        assertEquals(listOf("new", "x", "y"), library("new").restoredFrom(backup).names())
    }

    @Test
    fun theRestoreIsStoredAndPutBackWhenTheRestFails(): Unit = runBlocking {
        store.change(me) { library("a").withNewFolder("old", "Old")!!.withInFolder("t3_a", "old", true) }
        val before = store.load(me)
        val backup = one(PortableSavedLibrary(listOf(PortableSavedFolder("f", "New")), listOf(item("a", "f"), item("b"))))

        val failure = runCatching { controller.restoreBackup(backup) { throw IOException("commit") } }
        assertTrue(failure.exceptionOrNull() is IOException)
        assertEquals(before, store.load(me))

        var committed = 0
        controller.restoreBackup(null) { committed += 1 }
        assertEquals("a backup without the module changes nothing", before, store.load(me))
        controller.restoreBackup(backup) { committed += 1 }
        assertEquals(listOf("f"), store.load(me).folders.map { it.id })
        // Read from disk by a new process too, still marked.
        val reopened = SavedLibraryStore({ database }, CachePayloadSeal.Plain, Dispatchers.Unconfined).load(me)
        assertTrue(reopened.entry("t3_b")!!.fromBackup)

        controller.restoreBackup(emptyMap()) { committed += 1 }
        assertEquals(emptyList<Any>(), store.load(me).folders)
        assertEquals(listOf("a", "b"), store.load(me).names())
        assertEquals(3, committed)
        assertEquals(setOf(me), controller.portable.first().keys)
    }

    @Test
    fun savesAloneMakeOneAutomaticBackupADay() {
        var now = 1_000_000_000_000L
        val backups = SettingsBackupStore(File(folder.root, "backups"), "test", "device", now = { now })
        fun record(settings: SubshellSettings, saved: PortableSavedLibrary?, unread: Boolean = false) =
            backups.recordSettingsChange(settings, savedLibraryByAccount = saved?.let(::one), savedLibraryUnread = unread)
        val settings = SubshellSettings()
        val first = PortableSavedLibrary(items = listOf(item("a")))
        val second = PortableSavedLibrary(items = listOf(item("b"), item("a")))

        assertNotNull(record(settings, null))
        assertNotNull("switched on", record(settings, first))
        now += 60_000
        assertNull(record(settings, second))
        assertNull("not read yet", record(settings, null, unread = true))
        val changed = record(settings.copy(themeMode = io.github.brealorg.subshell.ui.theme.ThemeMode.entries.first { it != settings.themeMode }), null, unread = true)
        assertEquals("what the last one held stays", one(first), changed!!.savedLibraryByAccount)
        now += 24L * 60 * 60 * 1_000
        assertEquals(one(second), record(changed.settings, second)!!.savedLibraryByAccount)
        assertNotNull("switched off", record(changed.settings, null))
    }

    @Test
    fun theSwitchIsOffAtFirstAndDecidesWhatEveryBackupHolds() {
        val repository = SettingsBackupRepository(ApplicationProvider.getApplicationContext(), "test")
        val saved = one(PortableSavedLibrary(items = listOf(item("a"))))
        assertFalse(repository.savedLibraryBackupEnabled())
        assertNull(repository.saveCurrent("off", SubshellSettings(), savedLibraryByAccount = saved).savedLibraryByAccount)
        val file = SettingsSnapshotCodec.encode(snapshot(saved))
        assertNull(repository.importSnapshot(file).savedLibraryByAccount)

        repository.setSavedLibraryBackupEnabled(true)
        assertTrue(SettingsBackupRepository(ApplicationProvider.getApplicationContext(), "test").savedLibraryBackupEnabled())
        assertEquals(saved, repository.saveCurrent("on", SubshellSettings(), savedLibraryByAccount = saved).savedLibraryByAccount)
        assertEquals(saved, repository.importSnapshot(file).savedLibraryByAccount)
    }

    @Test
    fun thePreviewCountsFoldersAndWhatIsInThem() {
        val values = savedLibraryValuesByAccount(
            one(PortableSavedLibrary(listOf(PortableSavedFolder("f", "A")), listOf(item("a", "f"), item("b")))),
        )
        assertEquals(2, values.getValue(me).size)
    }
}
