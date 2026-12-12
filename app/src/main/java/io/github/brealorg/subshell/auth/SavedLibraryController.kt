package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.backup.PortableSavedLibrary
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.account.PostSaveRequest
import io.github.brealorg.subshell.data.account.RedditCommentsUiState
import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem
import io.github.brealorg.subshell.data.account.SavedLibraryChange
import io.github.brealorg.subshell.data.account.SavedLibraryUiEntry
import io.github.brealorg.subshell.data.account.SavedLibraryUiFolder
import io.github.brealorg.subshell.data.account.SavedLibraryUiState
import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import io.github.brealorg.subshell.data.savedlibrary.SavedLibrary
import io.github.brealorg.subshell.data.savedlibrary.SavedLibraryEntry
import io.github.brealorg.subshell.data.savedlibrary.SavedLibraryStore
import io.github.brealorg.subshell.data.savedlibrary.restoredFrom
import io.github.brealorg.subshell.data.savedlibrary.restoring
import io.github.brealorg.subshell.data.savedlibrary.toPortable
import io.github.brealorg.subshell.data.savedlibrary.withDeletedOnReddit
import io.github.brealorg.subshell.data.savedlibrary.withFolderNamed
import io.github.brealorg.subshell.data.savedlibrary.withInFolder
import io.github.brealorg.subshell.data.savedlibrary.withNewFolder
import io.github.brealorg.subshell.data.savedlibrary.withSaved
import io.github.brealorg.subshell.data.savedlibrary.without
import io.github.brealorg.subshell.data.savedlibrary.withoutFolder
import io.github.brealorg.subshell.model.Comment
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * SAVEDLIBRARY01: what the screens ask of the saved library, and what a save or unsave that Reddit
 * has answered does to it. It never asks Reddit for anything.
 */
internal class SavedLibraryController(
    private val scope: CoroutineScope,
    private val store: SavedLibraryStore?,
    mapDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val newFolderId: () -> String = { UUID.randomUUID().toString() },
) {
    private val shown = HashMap<String, Map<String, Pair<SavedLibraryEntry, SavedLibraryUiEntry>>>()
    private val mutableChange = MutableStateFlow<SavedLibraryChange?>(null)
    private var revision = 0L
    private val seen = ConcurrentHashMap<String, RedditSavedHistoryUiItem>()
    private val startedAt = ConcurrentHashMap<String, Long>()
    private val removed = ConcurrentHashMap<String, Pair<SavedLibraryEntry, Int>>()

    /** The libraries read so far, by account. */
    val uiState: StateFlow<Map<String, SavedLibraryUiState>> =
        (store?.library ?: MutableStateFlow(emptyMap()))
            .map { libraries ->
                shown.keys.retainAll(libraries.keys)
                libraries.mapValues { (account, library) -> library.toUiState(account) }
            }
            .flowOn(mapDispatcher)
            .stateIn(scope, SharingStarted.Eagerly, emptyMap())

    /** SAVEDLIBRARY02: the libraries read so far as a backup holds them; worked out only while collected. */
    val portable: Flow<Map<String, PortableSavedLibrary>> =
        (store?.library ?: MutableStateFlow(emptyMap()))
            .map { libraries -> libraries.mapValues { (_, library) -> library.toPortable() } }
            .distinctUntilChanged()
            .flowOn(mapDispatcher)

    /** The last save that could go in a folder, or unsave that can be undone; null once shown. */
    val change: StateFlow<SavedLibraryChange?> = mutableChange.asStateFlow()

    fun load(accountStableId: String) {
        val library = store ?: return
        scope.launch { bestEffort { val _ = library.load(accountStableId) } }
    }

    /** What is on screen where the reader taps Save or Unsave; Reddit's answer carries only the name. */
    fun noteItem(accountStableId: String, item: RedditSavedHistoryUiItem) {
        if (seen.size > NOTED_ITEMS_MAX) seen.clear()
        seen[key(accountStableId, item.fullname)] = item
    }

    /** Before the request goes out: a save answered after a logout must not bring the account's library back. */
    suspend fun onSaveStarted(request: PostSaveRequest) {
        val library = store ?: return
        startedAt[key(request.accountStableId, request.postFullname)] = library.generation(request.accountStableId)
    }

    /**
     * SAVEDLIBRARY01_A_SETTLED_SAVE_REACHES_THE_LIBRARY_V1: Reddit has answered. An unsaved item
     * goes, and is remembered with its folders for as long as the app runs: saving it again, with
     * Undo or the bookmark, puts it back where it was.
     */
    fun onSaveSettled(request: PostSaveRequest) {
        val library = store ?: return
        scope.launch { settle(library, request) }
    }

    private suspend fun settle(library: SavedLibraryStore, request: PostSaveRequest) {
        val account = request.accountStableId
        val name = key(account, request.postFullname)
        // SAVEDLIBRARYREVIEW01_AN_ITEM_UNSAVED_DURING_A_READ_STAYS_OUT_V1
        library.noteSettled(account, request.postFullname, request.saved)
        var takenOut: Pair<SavedLibraryEntry, Int>? = null
        val written = attempt {
            library.change(account, startedAt.remove(name)) { before ->
                if (request.saved) {
                    val earlier = removed[name]
                    when {
                        earlier != null && before.entry(request.postFullname) == null ->
                            before.restoring(earlier.first.copy(listedByReddit = true), earlier.second)
                        else -> (seen[name]?.toLibraryItem()?.let(before::withSaved) ?: before)
                    }
                } else {
                    takenOut = before.entries.withIndex()
                        .firstOrNull { it.value.fullname == request.postFullname }
                        ?.let { it.value to it.index }
                    before.without(request.postFullname)
                }
            }
        } ?: return
        val kept = written.entry(request.postFullname)
        if (kept != null) removed.remove(name)
        takenOut?.let { removed[name] = it }
        val told = takenOut?.first ?: kept?.takeIf { written.folders.isNotEmpty() && it.folderIds.isEmpty() } ?: return
        revision += 1
        mutableChange.value = SavedLibraryChange(account, told.item.toUiItem(), saved = request.saved, revision = revision)
    }

    fun changeShown(change: SavedLibraryChange) {
        mutableChange.compareAndSet(change, null)
    }

    /** [onDone] gets the new folder's id, or null when the name is blank or taken or it could not be stored. */
    fun createFolder(accountStableId: String, name: String, onDone: (String?) -> Unit) {
        val id = newFolderId()
        var made = false
        edit(accountStableId, { stored -> onDone(id.takeIf { made && stored != null }) }) { before ->
            before.withNewFolder(id, name)?.also { made = true } ?: before
        }
    }

    fun renameFolder(accountStableId: String, folderId: String, name: String) =
        edit(accountStableId) { it.withFolderNamed(folderId, name) ?: it }

    fun deleteFolder(accountStableId: String, folderId: String) =
        edit(accountStableId) { it.withoutFolder(folderId) }

    /** [item] is put in the library first when Reddit's list has not brought it yet. */
    fun setInFolder(accountStableId: String, item: RedditSavedHistoryUiItem, folderId: String, inside: Boolean) =
        edit(accountStableId) { before ->
            val known = if (before.entry(item.fullname) != null || !inside) before else before.withSaved(item.toLibraryItem())
            known.withInFolder(item.fullname, folderId, inside)
        }

    fun noteDeleted(accountStableId: String, fullname: String) {
        if (store?.library?.value?.get(accountStableId)?.entry(fullname)?.deletedOnReddit != false) return
        edit(accountStableId) { it.withDeletedOnReddit(fullname) }
    }

    /** A thread just read from Reddit: the saved comments in it that their authors have deleted. */
    fun noteThread(thread: RedditCommentsUiState) {
        val account = thread.accountStableId ?: return
        if (thread.fromCache || thread.loading || thread.failureKind != null || thread.comments.isEmpty()) return
        val saved = store?.library?.value?.get(account)?.entries.orEmpty()
            .filter { !it.deletedOnReddit && it.item is RedditSavedHistoryItem.CommentItem }
            .mapTo(HashSet()) { it.fullname }
        if (saved.isEmpty()) return
        val waiting = ArrayDeque(thread.comments)
        while (waiting.isNotEmpty()) {
            val comment: Comment = waiting.removeFirst()
            waiting.addAll(comment.children)
            val fullname = "t1_" + comment.id.removePrefix("t1_")
            if (fullname in saved && comment.author == DELETED && comment.body.trim() == DELETED) noteDeleted(account, fullname)
        }
    }

    /**
     * SAVEDLIBRARY02_A_RESTORE_IS_WHOLE_OR_NOT_AT_ALL_V1: the library is its own database, outside the
     * settings' one commit. It is written first, and put back when [commitRest] fails. Null: the
     * backup says nothing about it. An empty map is a backup without any folder.
     */
    suspend fun restoreBackup(libraries: Map<String, PortableSavedLibrary>?, commitRest: suspend () -> Unit) {
        val library = store
        if (library == null || libraries == null) return commitRest()
        val targets = libraries.ifEmpty { library.library.value.mapValues { PortableSavedLibrary() } }
        val before = LinkedHashMap<String, SavedLibrary>()
        try {
            targets.forEach { (account, backup) ->
                library.change(account) { now ->
                    before[account] = now
                    now.restoredFrom(backup)
                }
            }
            commitRest()
        } catch (failure: Throwable) {
            withContext(NonCancellable) {
                before.forEach { (account, earlier) -> bestEffort { library.change(account) { earlier } } }
            }
            throw failure
        }
    }

    private fun edit(
        accountStableId: String,
        onDone: (SavedLibrary?) -> Unit = {},
        change: (SavedLibrary) -> SavedLibrary,
    ) {
        val library = store ?: return onDone(null)
        scope.launch {
            val startedAt = library.generation(accountStableId)
            onDone(attempt { library.change(accountStableId, startedAt, change) })
        }
    }

    private fun SavedLibrary.toUiState(account: String): SavedLibraryUiState {
        // An entry that did not change keeps its row and its search text.
        val earlier = shown[account].orEmpty()
        val rows = entries.associate { entry ->
            entry.fullname to (
                earlier[entry.fullname]?.takeIf { it.first === entry } ?: (
                    entry to SavedLibraryUiEntry(
                        item = entry.item.toUiItem(),
                        folderIds = entry.folderIds,
                        listedByReddit = entry.listedByReddit,
                        deletedOnReddit = entry.deletedOnReddit,
                        fromBackup = entry.fromBackup,
                    )
                    )
                )
        }
        shown[account] = rows
        return SavedLibraryUiState(
            entries = entries.map { rows.getValue(it.fullname).second },
            folders = folders.map { SavedLibraryUiFolder(it.id, it.name) },
            complete = lastWalkEpochMillis != null,
        )
    }

    /** Null when it could not be stored; what is shown then stays as it was. */
    private suspend fun <T> attempt(block: suspend () -> T?): T? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private fun key(account: String, fullname: String) = "$account|$fullname"

    private companion object {
        const val DELETED = "[deleted]"
        const val NOTED_ITEMS_MAX = 50
    }
}

private fun RedditSavedHistoryUiItem.toLibraryItem(): RedditSavedHistoryItem = when (this) {
    is RedditSavedHistoryUiItem.PostItem -> RedditSavedHistoryItem.PostItem(post.copy(saved = true))
    is RedditSavedHistoryUiItem.CommentItem -> RedditSavedHistoryItem.CommentItem(comment, nsfw)
}
