package io.github.brealorg.subshell.data.savedlibrary

import io.github.brealorg.subshell.backup.PortableSavedFolder
import io.github.brealorg.subshell.backup.PortableSavedItem
import io.github.brealorg.subshell.backup.PortableSavedLibrary
import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.model.ProfileCommentFixture
import io.github.brealorg.subshell.model.ThreadPlacement

/** SAVEDLIBRARY02: what of the library goes in a backup; never the text or pictures. */
internal fun SavedLibrary.toPortable(): PortableSavedLibrary = PortableSavedLibrary(
    folders = folders.map { PortableSavedFolder(it.id, it.name) },
    items = entries.map { entry ->
        when (val item = entry.item) {
            is RedditSavedHistoryItem.PostItem -> PortableSavedItem(
                fullname = entry.fullname,
                title = item.post.title,
                community = item.post.community,
                author = item.post.author,
                permalink = item.post.permalink,
                folderIds = entry.folderIds.sorted(),
                nsfw = item.post.nsfw,
                deletedOnReddit = entry.deletedOnReddit,
            )
            is RedditSavedHistoryItem.CommentItem -> PortableSavedItem(
                fullname = entry.fullname,
                title = item.comment.postTitle.orEmpty(),
                community = item.comment.community.orEmpty(),
                author = item.comment.author,
                permalink = "/comments/${item.comment.postId.removePrefix("t3_")}/_/${entry.fullname.removePrefix("t1_")}/",
                folderIds = entry.folderIds.sorted(),
                nsfw = item.nsfw,
                deletedOnReddit = entry.deletedOnReddit,
            )
        }
    },
)

/**
 * SAVEDLIBRARY02_A_RESTORE_BRINGS_FOLDERS_NOT_UNSAVES_V1: the folders, and what is in them, become
 * the backup's; an empty backup leaves no folder. Nothing saved is removed, because what is saved is
 * Reddit's to say: an item the backup does not know stays, in no folder. One that is only in the
 * backup comes back with its title and link, beside its neighbour there.
 *
 * When anything came back that way Reddit's whole list is due again: it fills in what it still has,
 * and what it says was unsaved since the backup was made goes out again.
 */
internal fun SavedLibrary.restoredFrom(backup: PortableSavedLibrary): SavedLibrary {
    val restoredFolders = backup.folders.map { SavedLibraryFolder(it.id, it.name) }
    val folderIds = restoredFolders.mapTo(hashSetOf()) { it.id }
    val inBackup = backup.items.associateBy { it.fullname }
    val known = entries.mapTo(HashSet(entries.size * 2)) { it.fullname }

    val first = mutableListOf<SavedLibraryEntry>()
    val behind = HashMap<String, MutableList<SavedLibraryEntry>>()
    var group = first
    var firstKnown: String? = null
    backup.items.forEach { item ->
        if (item.fullname in known) {
            if (firstKnown == null) firstKnown = item.fullname
            group = behind.getOrPut(item.fullname) { mutableListOf() }
        } else {
            item.toEntry(folderIds)?.let(group::add)
        }
    }
    val result = ArrayList<SavedLibraryEntry>(entries.size + backup.items.size)
    entries.forEach { entry ->
        if (entry.fullname == firstKnown) result += first
        result += entry.copy(folderIds = inBackup[entry.fullname]?.folderIds.orEmpty().toSet() intersect folderIds)
        behind[entry.fullname]?.let(result::addAll)
    }
    // Nothing in common: what is here already is the newest.
    if (firstKnown == null) result += first
    return copy(
        entries = result,
        folders = restoredFolders,
        lastWalkEpochMillis = if (result.size == entries.size) lastWalkEpochMillis else null,
    )
}

private fun PortableSavedItem.toEntry(knownFolders: Set<String>): SavedLibraryEntry? {
    val thread = postId ?: return null
    val item = if (isComment) {
        RedditSavedHistoryItem.CommentItem(
            ProfileCommentFixture(
                id = fullname,
                author = author,
                postId = thread,
                age = "",
                body = "",
                score = 0,
                placement = ThreadPlacement.TOP,
                community = community.takeIf(String::isNotEmpty),
                postTitle = title.takeIf(String::isNotEmpty),
            ),
            nsfw = nsfw,
        )
    } else {
        RedditSavedHistoryItem.PostItem(
            Post(
                id = thread,
                community = community,
                author = author,
                age = "",
                title = title,
                score = 0,
                comments = 0,
                kind = PostKind.TEXT,
                nsfw = nsfw,
                saved = true,
                permalink = permalink,
            ),
        )
    }
    return SavedLibraryEntry(
        item = item,
        folderIds = folderIds.toSet() intersect knownFolders,
        deletedOnReddit = deletedOnReddit,
        fromBackup = true,
    )
}
