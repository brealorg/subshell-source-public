package io.github.brealorg.subshell.ui.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brealorg.subshell.backup.SettingsBackupRepository
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.ui.LocalSavedLibrary
import io.github.brealorg.subshell.ui.SubshellState

/**
 * SAVEDLIBRARY02: while the reader backs the saved library up, every signed-in account's is read
 * from its database and kept ready in [SubshellState.savedLibraryForBackup], beside the rest of what
 * a backup holds. Null until one has been read, so an unread library is never taken for an empty one.
 */
@Composable
internal fun SavedLibraryBackupEffect(state: SubshellState, backupRepository: SettingsBackupRepository) {
    val enabled by backupRepository.savedLibraryBackup.collectAsStateWithLifecycle()
    val library = LocalSavedLibrary.current
    val accounts = state.accountSessions
        .filter { it.source == AccountSessionSource.AUTHENTICATED }
        .mapTo(sortedSetOf()) { it.stableId.trim() }
        .toList()
    LaunchedEffect(state, enabled, accounts) {
        if (!enabled || accounts.isEmpty()) {
            state.savedLibraryForBackup = null
            return@LaunchedEffect
        }
        accounts.forEach(library.onLoad)
        library.portable.collect { read ->
            state.savedLibraryForBackup = read.filterKeys(accounts::contains).takeIf { it.isNotEmpty() }
        }
    }
}
