package io.github.brealorg.subshell.data.savedlibrary

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.SubshellCacheCodec
import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One item, folder or the account's own record; what it is about is only in [payload], sealed. */
@Entity(tableName = "saved_library_rows", primaryKeys = ["account", "row_key"])
internal data class SavedLibraryRow(
    val account: String,
    @ColumnInfo(name = "row_key") val rowKey: String,
    val type: Int,
    val position: Int,
    val payload: String,
)

@Dao
internal interface SavedLibraryDao {
    @Query("SELECT row_key FROM saved_library_rows WHERE account = :account ORDER BY type, position")
    fun keys(account: String): List<String>

    /** In parts: one long text post after another can pass what one cursor window holds. */
    @Query("SELECT * FROM saved_library_rows WHERE account = :account AND row_key IN (:keys)")
    fun rows(account: String, keys: List<String>): List<SavedLibraryRow>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun put(rows: List<SavedLibraryRow>)

    @Query("UPDATE saved_library_rows SET position = :position WHERE account = :account AND row_key = :rowKey")
    fun move(account: String, rowKey: String, position: Int)

    @Query("DELETE FROM saved_library_rows WHERE account = :account AND row_key = :rowKey")
    fun remove(account: String, rowKey: String)

    @Query("DELETE FROM saved_library_rows WHERE account = :account")
    fun removeAccount(account: String)
}

@Database(entities = [SavedLibraryRow::class], version = 1, exportSchema = true)
internal abstract class SavedLibraryDatabase : RoomDatabase() {
    abstract fun dao(): SavedLibraryDao
}

/**
 * SAVEDLIBRARY01_EACH_ROW_IS_SEALED_FOR_ITS_ACCOUNT_V1: one sealed row per item, so a save rewrites
 * one row and a damaged one costs only itself. A row that cannot be opened is left where it is and
 * never shown; a plain one is refused. Device-local (no-backup folder), removed at logout.
 *
 * Every change goes through [change], one at a time; what is shown is [library].
 */
internal class SavedLibraryStore(
    private val database: () -> SavedLibraryDatabase,
    private val seal: CachePayloadSeal,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()
    private val loaded = HashMap<String, SavedLibrary>()
    private val generations = HashMap<String, Long>()
    private val shown = MutableStateFlow<Map<String, SavedLibrary>>(emptyMap())

    /** The libraries read so far, by account. */
    val library: StateFlow<Map<String, SavedLibrary>> = shown.asStateFlow()

    suspend fun load(accountStableId: String): SavedLibrary = withContext(ioDispatcher) {
        mutex.withLock { loadLocked(accountStableId.trim()) }
    }

    // SAVEDLIBRARYREVIEW01_AN_ITEM_UNSAVED_DURING_A_READ_STAYS_OUT_V1: an unsave settled while
    // Reddit's Saved list was being read must not come back from a page read before it.
    private val unsavedLock = Any()
    private var settledSequence = 0L
    private val unsavedAt = HashMap<String, LinkedHashMap<String, Long>>()

    /** Taken when a read of Reddit's Saved list starts; see [unsavedSince]. */
    fun readMark(): Long = synchronized(unsavedLock) { settledSequence }

    /** Reddit settled a save or an unsave of [fullname]: an unsave is kept out of reads begun before it. */
    fun noteSettled(accountStableId: String, fullname: String, saved: Boolean) {
        synchronized(unsavedLock) {
            val account = accountStableId.trim()
            settledSequence += 1
            val names = unsavedAt.getOrPut(account) { LinkedHashMap() }
            names.remove(fullname)
            if (!saved) names[fullname] = settledSequence
            while (names.size > UNSAVED_REMEMBERED) names.remove(names.keys.first())
        }
    }

    /** The items unsaved after [mark] was taken: a page read since then still lists them. */
    fun unsavedSince(accountStableId: String, mark: Long): Set<String> = synchronized(unsavedLock) {
        unsavedAt[accountStableId.trim()].orEmpty().filterValues { it > mark }.keys.toSet()
    }

    /** Read before a request whose answer is to be kept; see [change]. */
    suspend fun generation(accountStableId: String): Long = mutex.withLock { generations[accountStableId.trim()] ?: 0L }

    /**
     * Applies [edit] and stores what it changed. With [startedAt], nothing is written once the
     * account was logged out since (an answer that came late brings nothing back). Null: not written.
     */
    suspend fun change(
        accountStableId: String,
        startedAt: Long? = null,
        edit: (SavedLibrary) -> SavedLibrary,
    ): SavedLibrary? = withContext(ioDispatcher) {
        val account = accountStableId.trim()
        mutex.withLock {
            if (startedAt != null && startedAt != (generations[account] ?: 0L)) return@withLock null
            val before = loadLocked(account)
            val after = edit(before)
            if (after != before) {
                write(account, before, after)
                show(account, after)
            }
            after
        }
    }

    suspend fun forgetAccount(accountStableId: String) = withContext(ioDispatcher) {
        val account = accountStableId.trim()
        mutex.withLock {
            generations[account] = (generations[account] ?: 0L) + 1
            synchronized(unsavedLock) { unsavedAt.remove(account) }
            loaded.remove(account)
            shown.value = shown.value - account
            database().dao().removeAccount(digest(account))
        }
    }

    private fun show(account: String, library: SavedLibrary) {
        loaded[account] = library
        shown.value = shown.value + (account to library)
    }

    private fun loadLocked(account: String): SavedLibrary {
        loaded[account]?.let { return it }
        val dao = database().dao()
        val accountKey = digest(account)
        val entries = mutableListOf<Pair<Int, SavedLibraryEntry>>()
        val folders = mutableListOf<Pair<Int, SavedLibraryFolder>>()
        var walkedAt: Long? = null
        dao.keys(accountKey).chunked(ROWS_PER_READ).forEach { keys ->
            dao.rows(accountKey, keys).forEach { row ->
                val text = open(row, account) ?: return@forEach
                // A row this build cannot read is skipped, not removed.
                bestEffort {
                    when (row.type) {
                        TYPE_ITEM -> entries += row.position to json.decodeFromString(ItemPayload.serializer(), text).toEntry()
                        TYPE_FOLDER -> folders += row.position to
                            json.decodeFromString(FolderPayload.serializer(), text).let { SavedLibraryFolder(it.id, it.name) }
                        TYPE_ACCOUNT -> walkedAt = json.decodeFromString(AccountPayload.serializer(), text).lastWalk
                        else -> Unit
                    }
                }
            }
        }
        val library = SavedLibrary(
            entries = entries.sortedBy { it.first }.map { it.second }.distinctBy { it.fullname },
            folders = folders.sortedBy { it.first }.map { it.second },
            lastWalkEpochMillis = walkedAt,
        )
        show(account, library)
        return library
    }

    private fun open(row: SavedLibraryRow, account: String): String? = runCatching {
        check(!seal.encrypts || CachePayloadSeal.isSealed(row.payload)) { "A plain saved-library row is refused" }
        seal.openForAccount(row.payload, PLACE, account)
    }.getOrNull()

    private fun write(account: String, before: SavedLibrary, after: SavedLibrary) {
        val accountKey = digest(account)
        val puts = mutableListOf<SavedLibraryRow>()
        val moves = mutableListOf<Pair<String, Int>>()
        val removals = mutableListOf<String>()

        fun <T> differences(old: List<T>, new: List<T>, type: Int, key: (T) -> String, text: (T) -> String) {
            val known = old.withIndex().associateBy { key(it.value) }
            new.forEachIndexed { position, value ->
                val name = key(value)
                val earlier = known[name]
                when {
                    earlier == null || earlier.value != value ->
                        puts += SavedLibraryRow(accountKey, rowKey(account, type, name), type, position, sealed(text(value), account))
                    earlier.index != position -> moves += rowKey(account, type, name) to position
                }
            }
            val kept = new.mapTo(HashSet(new.size * 2), key)
            old.filter { key(it) !in kept }.mapTo(removals) { rowKey(account, type, key(it)) }
        }
        differences(before.entries, after.entries, TYPE_ITEM, { it.fullname }) {
            json.encodeToString(ItemPayload.serializer(), ItemPayload.of(it))
        }
        differences(before.folders, after.folders, TYPE_FOLDER, { it.id }) {
            json.encodeToString(FolderPayload.serializer(), FolderPayload(it.id, it.name))
        }
        if (before.lastWalkEpochMillis != after.lastWalkEpochMillis) {
            puts += SavedLibraryRow(
                accountKey, rowKey(account, TYPE_ACCOUNT, ""), TYPE_ACCOUNT, 0,
                sealed(json.encodeToString(AccountPayload.serializer(), AccountPayload(after.lastWalkEpochMillis)), account),
            )
        }
        val open = database()
        open.runInTransaction {
            val dao = open.dao()
            removals.forEach { dao.remove(accountKey, it) }
            if (puts.isNotEmpty()) dao.put(puts)
            moves.forEach { (key, position) -> dao.move(accountKey, key, position) }
        }
    }

    /** A value that could not be sealed is never stored over a readable one. */
    private fun sealed(text: String, account: String): String {
        val stored = seal.sealForAccount(text, PLACE, account)
        if (stored.startsWith(CachePayloadSeal.UNAVAILABLE_PREFIX)) throw IOException("The saved library could not be sealed")
        return stored
    }

    private fun rowKey(account: String, type: Int, name: String) = digest("$account\u0000$type\u0000$name")

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    companion object {
        private const val PLACE = "library/saved"
        private const val TYPE_ACCOUNT = 0
        private const val TYPE_FOLDER = 1
        private const val TYPE_ITEM = 2
        private const val ROWS_PER_READ = 50
        internal const val DATABASE_FILE = "saved-library-v1.db"
        private val json = Json { ignoreUnknownKeys = true }

        @Volatile
        private var process: SavedLibraryStore? = null

        /** The one store of this process: two would each hold their own copy. */
        fun of(context: Context): SavedLibraryStore = process ?: synchronized(this) {
            process ?: context.applicationContext.let { app ->
                val database by lazy {
                    Room.databaseBuilder(
                        app,
                        SavedLibraryDatabase::class.java,
                        File(app.noBackupFilesDir, DATABASE_FILE).absolutePath,
                    ).build()
                }
                SavedLibraryStore({ database }, CachePayloadSeal.production(app)).also { process = it }
            }
        }
    }
}

@Serializable
private data class ItemPayload(
    val kind: String,
    val content: String,
    val folders: List<String> = emptyList(),
    val listed: Boolean = true,
    val deleted: Boolean = false,
    val nsfw: Boolean = false,
    val fromBackup: Boolean = false,
) {
    fun toEntry() = SavedLibraryEntry(
        item = when (kind) {
            POST -> RedditSavedHistoryItem.PostItem(SubshellCacheCodec.decodePost(content))
            COMMENT -> RedditSavedHistoryItem.CommentItem(SubshellCacheCodec.decodeProfileComment(content), nsfw = nsfw)
            else -> error("Unknown saved item kind")
        },
        folderIds = folders.toSet(),
        listedByReddit = listed,
        deletedOnReddit = deleted,
        fromBackup = fromBackup,
    )

    companion object {
        private const val POST = "post"
        private const val COMMENT = "comment"

        fun of(entry: SavedLibraryEntry) = ItemPayload(
            kind = if (entry.item is RedditSavedHistoryItem.PostItem) POST else COMMENT,
            content = when (val item = entry.item) {
                is RedditSavedHistoryItem.PostItem -> SubshellCacheCodec.encodePost(item.post)
                is RedditSavedHistoryItem.CommentItem -> SubshellCacheCodec.encodeProfileComment(item.comment)
            },
            folders = entry.folderIds.sorted(),
            listed = entry.listedByReddit,
            deleted = entry.deletedOnReddit,
            nsfw = (entry.item as? RedditSavedHistoryItem.CommentItem)?.nsfw == true,
            fromBackup = entry.fromBackup,
        )
    }
}

@Serializable
private data class FolderPayload(val id: String, val name: String)

@Serializable
private data class AccountPayload(val lastWalk: Long? = null)

/** Unsaves remembered per account for reads still running; a read takes seconds, not hundreds of unsaves. */
private const val UNSAVED_REMEMBERED = 500
