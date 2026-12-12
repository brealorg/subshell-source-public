package io.github.brealorg.subshell.data.account

import androidx.compose.runtime.Immutable
import java.util.Locale

/** SAVEDLIBRARY01: one account's saved library as the screens see it. */
@Immutable
data class SavedLibraryUiState(
    /** Newest save first. */
    val entries: List<SavedLibraryUiEntry> = emptyList(),
    val folders: List<SavedLibraryUiFolder> = emptyList(),
    /** Reddit's whole list was read at least once; before that a search covers only what came so far. */
    val complete: Boolean = false,
) {
    fun folder(id: String?): SavedLibraryUiFolder? = folders.firstOrNull { it.id == id }

    fun entry(fullname: String): SavedLibraryUiEntry? = entries.firstOrNull { it.fullname == fullname }
}

@Immutable
data class SavedLibraryUiFolder(val id: String, val name: String)

@Immutable
data class SavedLibraryUiEntry(
    val item: RedditSavedHistoryUiItem,
    val folderIds: Set<String> = emptySet(),
    val listedByReddit: Boolean = true,
    val deletedOnReddit: Boolean = false,
    /** Only its title and link are here until Reddit is read again. */
    val fromBackup: Boolean = false,
) {
    val fullname: String get() = item.fullname

    val kind: SavedLibraryKind = when (item) {
        is RedditSavedHistoryUiItem.PostItem -> SavedLibraryKind.POSTS
        is RedditSavedHistoryUiItem.CommentItem -> SavedLibraryKind.COMMENTS
    }

    val community: String? = item.savedCommunity

    /** Made once, where the library is read and not while the reader types. */
    internal val searchText: String = when (item) {
        is RedditSavedHistoryUiItem.PostItem ->
            listOfNotNull(item.post.title, item.post.body, item.post.author, item.post.community, item.post.flair, item.post.domain)
        is RedditSavedHistoryUiItem.CommentItem ->
            listOfNotNull(item.comment.postTitle, item.comment.body, item.comment.author, item.comment.community)
    }.joinToString("\n").lowercase(Locale.ROOT)
}

enum class SavedLibraryKind { POSTS, COMMENTS }

internal val RedditSavedHistoryUiItem.savedCommunity: String?
    get() = when (this) {
        is RedditSavedHistoryUiItem.PostItem -> post.community
        is RedditSavedHistoryUiItem.CommentItem -> comment.community
    }?.trim()?.removePrefix("/")?.removePrefix("r/")?.takeIf(String::isNotEmpty)

/** What the reader looks for in Saved. It belongs to one account and is kept while the app runs. */
@Immutable
data class SavedLibraryFilter(
    val accountStableId: String = "",
    val query: String = "",
    val folderId: String? = null,
    val kind: SavedLibraryKind? = null,
    val community: String? = null,
) {
    val active: Boolean get() = query.isNotBlank() || folderId != null || kind != null || community != null
}

/** Every word of the query somewhere in the title, text, author or community, in any order. */
internal fun List<SavedLibraryUiEntry>.matching(filter: SavedLibraryFilter): List<SavedLibraryUiEntry> {
    val words = filter.query.lowercase(Locale.ROOT).split(SAVED_QUERY_SPACE).filter(String::isNotEmpty)
    return filter { entry ->
        (filter.folderId == null || filter.folderId in entry.folderIds) &&
            (filter.kind == null || entry.kind == filter.kind) &&
            (filter.community == null || entry.community.equals(filter.community, ignoreCase = true)) &&
            words.all(entry.searchText::contains)
    }
}

/** A save or unsave that Reddit has answered; [revision] tells two of the same item apart. */
@Immutable
data class SavedLibraryChange(
    val accountStableId: String,
    val item: RedditSavedHistoryUiItem,
    val saved: Boolean,
    val revision: Long,
)

private val SAVED_QUERY_SPACE = Regex("\\s+")
