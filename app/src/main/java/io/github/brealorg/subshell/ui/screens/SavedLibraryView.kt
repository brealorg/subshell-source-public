package io.github.brealorg.subshell.ui.screens

import androidx.compose.runtime.Immutable
import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem
import io.github.brealorg.subshell.data.account.SavedLibraryFilter
import io.github.brealorg.subshell.data.account.SavedLibraryUiEntry
import io.github.brealorg.subshell.data.account.SavedLibraryUiState
import io.github.brealorg.subshell.data.account.matching

/** SAVEDLIBRARY01: what the Saved page shows: its rows and what can be chosen above them. */
@Immutable
internal data class SavedLibraryView(
    val items: List<RedditSavedHistoryUiItem>,
    /** Null while the library has not been read: the page is then Reddit's list alone. */
    val library: SavedLibraryUiState? = null,
    val filter: SavedLibraryFilter = SavedLibraryFilter(),
    /** How many saved items the reader may see; what is hidden is not counted. */
    val total: Int = 0,
    val folderSizes: Map<String, Int> = emptyMap(),
    /** The communities with something saved, most first. */
    val communities: List<Pair<String, Int>> = emptyList(),
    private val entries: Map<String, SavedLibraryUiEntry> = emptyMap(),
) {
    val searchShown: Boolean get() = library != null && (total > 0 || library.folders.isNotEmpty())

    fun entry(item: RedditSavedHistoryUiItem): SavedLibraryUiEntry? = entries[item.fullname]
}

/**
 * Without a filter: Reddit's pages as they come, the saves made since above them, and once
 * Reddit's list has ended ([listEnded]) what the library holds beyond it. With one: the library.
 * [shows] keeps hidden communities and NSFW out of the rows and of every number.
 */
internal fun savedLibraryView(
    library: SavedLibraryUiState?,
    paged: List<RedditSavedHistoryUiItem>,
    listEnded: Boolean,
    filter: SavedLibraryFilter,
    shows: (RedditSavedHistoryUiItem) -> Boolean,
): SavedLibraryView {
    val shownPages = paged.filter(shows)
    if (library == null) return SavedLibraryView(items = shownPages)
    val visible = library.entries.filter { shows(it.item) }
    // A folder deleted meanwhile no longer narrows anything.
    val current = if (filter.folderId != null && library.folder(filter.folderId) == null) filter.copy(folderId = null) else filter
    val items = if (current.active) {
        visible.matching(current).map { it.item }
    } else {
        val onPages = paged.mapTo(HashSet(paged.size * 2)) { it.fullname }
        val newer = visible.indexOfFirst { it.fullname in onPages }.coerceAtLeast(0)
        visible.take(newer).map { it.item } +
            shownPages +
            if (listEnded) visible.drop(newer).filter { it.fullname !in onPages }.map { it.item } else emptyList()
    }
    return SavedLibraryView(
        items = items,
        library = library,
        filter = current,
        total = visible.size,
        folderSizes = visible.flatMap { it.folderIds }.groupingBy { it }.eachCount(),
        communities = visible.mapNotNull { it.community }
            .groupBy { it.lowercase() }
            .map { (_, names) -> names.first() to names.size }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.first }),
        entries = library.entries.associateBy { it.fullname },
    )
}
