package io.github.brealorg.subshell.ui

import androidx.compose.runtime.staticCompositionLocalOf
import io.github.brealorg.subshell.backup.PortableSavedLibrary
import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem
import io.github.brealorg.subshell.data.account.SavedLibraryChange
import io.github.brealorg.subshell.data.account.SavedLibraryUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** SAVEDLIBRARY01: the saved library for every screen with a Save; by account stable ID. */
internal data class SavedLibraryEntryPoints(
    val libraries: Map<String, SavedLibraryUiState> = emptyMap(),
    val change: SavedLibraryChange? = null,
    val onChangeShown: (SavedLibraryChange) -> Unit = {},
    val onLoad: (String) -> Unit = {},
    val onItemSeen: (String, RedditSavedHistoryUiItem) -> Unit = { _, _ -> },
    val onDeletedOnReddit: (String, String) -> Unit = { _, _ -> },
    val onCreateFolder: (String, String, (String?) -> Unit) -> Unit = { _, _, done -> done(null) },
    val onRenameFolder: (String, String, String) -> Unit = { _, _, _ -> },
    val onDeleteFolder: (String, String) -> Unit = { _, _ -> },
    /** SAVEDLIBRARY02: as a backup holds them; collected only while the reader backs them up. */
    val portable: Flow<Map<String, PortableSavedLibrary>> = emptyFlow(),
    /** Restores these, then runs the rest of the restore; throws and puts them back when that fails. */
    val onRestoreBackup: suspend (Map<String, PortableSavedLibrary>?, suspend () -> Unit) -> Unit = { _, rest -> rest() },
    val onSetInFolder: (String, RedditSavedHistoryUiItem, String, Boolean) -> Unit = { _, _, _, _ -> },
)

internal val LocalSavedLibrary =
    staticCompositionLocalOf { SavedLibraryEntryPoints() }
