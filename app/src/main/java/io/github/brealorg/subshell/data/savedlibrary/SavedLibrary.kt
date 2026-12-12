package io.github.brealorg.subshell.data.savedlibrary

import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem

/**
 * SAVEDLIBRARY01_SAVED_ITEMS_ARE_AN_ARCHIVE_V1 (owner 2026-12-10): what the reader saved, with
 * the folders they put it in. Reddit lists about the newest 1 000 saves and has no folders for
 * everyone; the Saved list's cache is replaced by every refresh. This is kept on the phone, per
 * account, newest first. Nothing here reads or writes Reddit.
 */
internal data class SavedLibrary(
    val entries: List<SavedLibraryEntry> = emptyList(),
    val folders: List<SavedLibraryFolder> = emptyList(),
    /** When Reddit's whole list was last read through; null until it was once. */
    val lastWalkEpochMillis: Long? = null,
) {
    fun entry(fullname: String): SavedLibraryEntry? = entries.firstOrNull { it.fullname == fullname }

    fun folder(id: String): SavedLibraryFolder? = folders.firstOrNull { it.id == id }
}

internal data class SavedLibraryFolder(val id: String, val name: String)

internal data class SavedLibraryEntry(
    val item: RedditSavedHistoryItem,
    val folderIds: Set<String> = emptySet(),
    /** False once a whole read of Reddit's list did not bring it where it should have been. */
    val listedByReddit: Boolean = true,
    /** Deleted on Reddit: the title stays, the text and pictures are gone. */
    val deletedOnReddit: Boolean = false,
    /** Restored from a backup and not read from Reddit since: only its title and link are here. */
    val fromBackup: Boolean = false,
) {
    val fullname: String get() = item.fullname
}

/**
 * One page of Reddit's Saved list, read after [after] (null: the first page). Known items take the
 * new content and stay where they are; an unknown one goes in behind its neighbour on the page.
 * Only [withWholeList] reorders or leaves anything out.
 */
internal fun SavedLibrary.withPage(items: List<RedditSavedHistoryItem>, after: String?): SavedLibrary {
    if (items.isEmpty()) return this
    val result = entries.toMutableList()
    var previous = after?.let { name -> result.indexOfFirst { it.fullname == name }.takeIf { it >= 0 } ?: result.lastIndex } ?: -1
    items.distinctBy(RedditSavedHistoryItem::fullname).forEach { item ->
        val known = result.indexOfFirst { it.fullname == item.fullname }
        if (known >= 0) {
            result[known] = result[known].readAgain(item)
            previous = known
        } else {
            previous += 1
            result.add(previous, SavedLibraryEntry(item))
        }
    }
    return copy(entries = result)
}

/** What Reddit says of one saved item its Saved list left out. */
internal enum class SavedItemAnswer {
    SAVED,
    UNSAVED,

    /** Deleted by its author. */
    DELETED,

    /** Reddit does not show it: a private community, or gone for good. */
    NOT_SHOWN,
}

/**
 * SAVEDLIBRARY01_A_MISSING_ITEM_IS_NOT_PROOF_V1: Reddit's whole list, read to its end. Its order
 * becomes the library's. What it did not bring:
 * - past the end of a long list: kept, Reddit lists no further;
 * - where the list should have had it: unsaved somewhere else, removed by the community's
 *   moderators (Reddit then lists it no more, though it is still saved; seen 2026-12-11), or in a
 *   community that is private just now. [answers] is what Reddit said of each ([toAskAbout]). Only
 *   an item Reddit says is unsaved goes, and not when it is in a folder. One without an answer stays
 *   as it was, for the next whole read.
 * An empty list over a library that holds something changes nothing.
 */
internal fun SavedLibrary.withWholeList(
    listed: List<RedditSavedHistoryItem>,
    nowEpochMillis: Long,
    answers: Map<String, SavedItemAnswer> = emptyMap(),
): SavedLibrary {
    val walked = listed.distinctBy(RedditSavedHistoryItem::fullname)
    if (walked.isEmpty()) return if (entries.isEmpty()) copy(lastWalkEpochMillis = nowEpochMillis) else this
    val known = entries.associateBy { it.fullname }
    val (left, past) = leftOutOf(walked)
    val result = ArrayList<SavedLibraryEntry>(entries.size + walked.size)
    walked.mapTo(result) { item -> known[item.fullname]?.readAgain(item) ?: SavedLibraryEntry(item) }
    left.forEach { (index, entry) ->
        val answer = answers[entry.fullname]
        val filed = entry.folderIds.isNotEmpty()
        if (answer == SavedItemAnswer.UNSAVED && !filed) return@forEach
        // Behind the nearest item before it that is still there.
        val neighbour = (index - 1 downTo 0).firstNotNullOfOrNull { before ->
            result.indexOfFirst { it.fullname == entries[before].fullname }.takeIf { it >= 0 }
        } ?: -1
        val kept = if (answer == SavedItemAnswer.DELETED && !entry.deletedOnReddit) {
            entry.copy(item = entry.item.withoutContent(), deletedOnReddit = true)
        } else {
            entry
        }
        result.add(neighbour + 1, if (answer != null || filed) kept.copy(listedByReddit = false) else kept)
    }
    past.mapTo(result) { it.value }
    return copy(entries = result, lastWalkEpochMillis = nowEpochMillis)
}

/** The items only Reddit can tell about: left out of its list, in no folder, and not answered before. */
internal fun SavedLibrary.toAskAbout(listed: List<RedditSavedHistoryItem>): List<SavedLibraryEntry> =
    if (listed.isEmpty()) {
        emptyList()
    } else {
        leftOutOf(listed).first.map { it.value }.filter { it.listedByReddit && it.folderIds.isEmpty() }
    }

/** What [walked] does not have: where it should have been, and past its end. */
private fun SavedLibrary.leftOutOf(
    walked: List<RedditSavedHistoryItem>,
): Pair<List<IndexedValue<SavedLibraryEntry>>, List<IndexedValue<SavedLibraryEntry>>> {
    val names = walked.mapTo(HashSet(walked.size * 2)) { it.fullname }
    // The list's own end in the library; everything is inside it when the list is short.
    val end = if (names.size < REDDIT_SAVED_LIST_SURELY_WHOLE) {
        entries.size
    } else {
        val position = entries.withIndex().associate { (index, entry) -> entry.fullname to index }
        walked.asReversed().firstNotNullOfOrNull { position[it.fullname] } ?: -1
    }
    return entries.withIndex().filter { (_, entry) -> entry.fullname !in names }.partition { (index, _) -> index < end }
}

/** Saved here just now: the newest save. An item unsaved and saved again keeps its folders. */
internal fun SavedLibrary.withSaved(item: RedditSavedHistoryItem): SavedLibrary {
    val entry = entry(item.fullname)?.readAgain(item) ?: SavedLibraryEntry(item)
    return copy(entries = listOf(entry) + entries.filterNot { it.fullname == item.fullname })
}

/** Unsaved by the reader; [restoring] with what [entry] was and where puts it back (Undo). */
internal fun SavedLibrary.without(fullname: String): SavedLibrary =
    if (entry(fullname) == null) this else copy(entries = entries.filterNot { it.fullname == fullname })

internal fun SavedLibrary.restoring(entry: SavedLibraryEntry, index: Int): SavedLibrary {
    val others = entries.filterNot { it.fullname == entry.fullname }
    val stillThere = folders.mapTo(hashSetOf()) { it.id }
    val restored = entry.copy(folderIds = entry.folderIds intersect stillThere)
    return copy(entries = others.toMutableList().apply { add(index.coerceIn(0, size), restored) })
}

/**
 * SAVEDLIBRARY01_A_DELETED_POSTS_TEXT_GOES_V1 (owner 2026-12-10): once the app knows that the
 * author deleted it, only the title, the place and the folders stay.
 */
internal fun SavedLibrary.withDeletedOnReddit(fullname: String): SavedLibrary {
    val at = entries.indexOfFirst { it.fullname == fullname }
    if (at < 0 || entries[at].deletedOnReddit) return this
    return copy(
        entries = entries.toMutableList().apply {
            this[at] = this[at].copy(item = this[at].item.withoutContent(), deletedOnReddit = true)
        },
    )
}

/** Null when the name is blank or another folder has it. */
internal fun SavedLibrary.withNewFolder(id: String, name: String): SavedLibrary? {
    val clean = cleanFolderName(name) ?: return null
    if (folders.any { it.id == id || it.name.equals(clean, ignoreCase = true) }) return null
    return copy(folders = folders + SavedLibraryFolder(id, clean))
}

internal fun SavedLibrary.withFolderNamed(id: String, name: String): SavedLibrary? {
    val clean = cleanFolderName(name) ?: return null
    if (folder(id) == null || folders.any { it.id != id && it.name.equals(clean, ignoreCase = true) }) return null
    return copy(folders = folders.map { if (it.id == id) it.copy(name = clean) else it })
}

/** The folder goes; what was in it stays saved. */
internal fun SavedLibrary.withoutFolder(id: String): SavedLibrary = copy(
    folders = folders.filterNot { it.id == id },
    entries = entries.map { if (id in it.folderIds) it.copy(folderIds = it.folderIds - id) else it },
)

internal fun SavedLibrary.withInFolder(fullname: String, folderId: String, inside: Boolean): SavedLibrary {
    if (folder(folderId) == null) return this
    return copy(
        entries = entries.map { entry ->
            if (entry.fullname != fullname) {
                entry
            } else {
                entry.copy(folderIds = if (inside) entry.folderIds + folderId else entry.folderIds - folderId)
            }
        },
    )
}

/** Read from Reddit again: the new content, the reader's folders. */
private fun SavedLibraryEntry.readAgain(read: RedditSavedHistoryItem): SavedLibraryEntry =
    if (read.deletedByItsAuthor()) {
        // Reddit's own list says "[deleted]"; a title it no longer gives is kept from before.
        copy(item = (if (read.titleIsGone()) item else read).withoutContent(), listedByReddit = true, deletedOnReddit = true, fromBackup = false)
    } else {
        copy(item = read, listedByReddit = true, deletedOnReddit = false, fromBackup = false)
    }

private fun RedditSavedHistoryItem.deletedByItsAuthor(): Boolean = when (this) {
    is RedditSavedHistoryItem.PostItem -> post.author == DELETED && post.body.trim() == DELETED
    is RedditSavedHistoryItem.CommentItem -> comment.author == DELETED && comment.body.trim() == DELETED
}

private fun RedditSavedHistoryItem.titleIsGone(): Boolean = when (this) {
    is RedditSavedHistoryItem.PostItem -> post.title.isBlank() || post.title.trim().startsWith("[deleted")
    is RedditSavedHistoryItem.CommentItem -> comment.postTitle.isNullOrBlank()
}

private fun RedditSavedHistoryItem.withoutContent(): RedditSavedHistoryItem = when (this) {
    is RedditSavedHistoryItem.PostItem -> RedditSavedHistoryItem.PostItem(
        // Built new, so a field added to Post later is left out, not kept by accident.
        io.github.brealorg.subshell.model.Post(
            id = post.id,
            community = post.community,
            author = DELETED,
            age = post.age,
            title = post.title,
            score = post.score,
            comments = post.comments,
            kind = io.github.brealorg.subshell.model.PostKind.TEXT,
            nsfw = post.nsfw,
            saved = true,
            permalink = post.permalink,
        ),
    )
    is RedditSavedHistoryItem.CommentItem -> copy(comment = comment.copy(author = DELETED, body = DELETED))
}

private fun cleanFolderName(name: String): String? =
    name.replace(WHITESPACE, " ").trim().take(SAVED_FOLDER_NAME_MAX_LENGTH).trim().takeIf(String::isNotEmpty)

internal const val SAVED_FOLDER_NAME_MAX_LENGTH = 50

/**
 * Reddit stops near 1 000 and drops what it cannot show from the pages, so a cut list can be
 * shorter than that. Only a list well under it is taken as everything.
 */
internal const val REDDIT_SAVED_LIST_SURELY_WHOLE = 500

private const val DELETED = "[deleted]"
private val WHITESPACE = Regex("\\s+")
