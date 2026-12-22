package io.github.brealorg.subshell.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.ui.LocalSavedLibrary
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.noticeInfo
import io.github.brealorg.subshell.ui.symbols.Symbols

/**
 * SAVEDLIBRARY01_ONE_FOLDER_SHEET_FOR_THE_WHOLE_APP_V1: hears what is saved and unsaved anywhere,
 * says what can be done about it (a folder, Undo), and shows the folder sheet when it is asked for.
 */
@Composable
internal fun SavedLibraryHost(state: SubshellState) {
    val library = LocalSavedLibrary.current
    val notices = LocalViewportErrorHostState.current
    LaunchedEffect(state, library.onItemSeen) { state.setSavedItemListener(library.onItemSeen) }
    LaunchedEffect(library.change) {
        val change = library.change ?: return@LaunchedEffect
        library.onChangeShown(change)
        if (change.accountStableId != state.activeAccountId) return@LaunchedEffect
        if (change.item.fullname in state.savedBulkChange) {
            state.savedBulkChange -= change.item.fullname
            return@LaunchedEffect
        }
        if (change.saved) {
            notices.noticeInfo(
                title = UiText.Resource(R.string.saved_notice_saved),
                message = UiText.Resource(R.string.saved_notice_saved_text),
                action = UiText.Resource(R.string.saved_add_to_folder),
            ) { state.savedFolderChoice = change.item }
        } else {
            notices.noticeInfo(
                title = UiText.Resource(R.string.saved_notice_removed),
                message = UiText.Resource(R.string.saved_notice_removed_text),
                action = UiText.Resource(R.string.comp_undo),
            ) { state.setSaved(change.item, true) }
        }
    }
    // The open post says that its author deleted it: the library keeps its title, not its text.
    val open = state.selectedPost
    LaunchedEffect(open?.id, open?.author, open?.body, library.libraries.keys) {
        if (open != null && open.author == DELETED && open.body.trim() == DELETED) {
            library.onDeletedOnReddit(state.activeAccountId, "t3_" + open.id.removePrefix("t3_"))
        }
    }
    SavedFolderSheet(state)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SavedFolderSheet(state: SubshellState) {
    // REFINE03_SAVED_ITEMS_ARE_SELECTED_TOGETHER_V1: one item, or several chosen together; a folder
    // is on when every one of them is in it, and a switch puts all of them in or takes all out.
    val items = state.savedFolderChoice?.let(::listOf) ?: state.savedFolderChoiceMany?.takeIf { it.isNotEmpty() } ?: return
    val points = LocalSavedLibrary.current
    val account = state.activeAccountId
    LaunchedEffect(account) { points.onLoad(account) }
    val library = points.libraries[account]
    val insideAll: (String) -> Boolean = { folderId ->
        items.all { item -> folderId in library?.entry(item.fullname)?.folderIds.orEmpty() }
    }
    var naming by rememberSaveable { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = {
            state.savedFolderChoice = null
            state.savedFolderChoiceMany = null
        },
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Text(
            if (items.size == 1) {
                stringResource(R.string.saved_add_to_folder)
            } else {
                pluralStringResource(R.plurals.saved_add_many_to_folder, items.size, items.size)
            },
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        )
        LazyColumn {
            items(library?.folders.orEmpty(), key = { it.id }) { folder ->
                val size = savedFolderShownSize(library?.entries.orEmpty(), folder.id, state::showsSavedItem)
                ListItem(
                    content = { Text(folder.name) },
                    supportingContent = { Text(pluralStringResource(R.plurals.saved_items, size, size)) },
                    trailingContent = { Switch(checked = insideAll(folder.id), onCheckedChange = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.toggleable(value = insideAll(folder.id), role = Role.Switch) { on ->
                        items.forEach { item -> points.onSetInFolder(account, item, folder.id, on) }
                    },
                )
            }
            item("new-folder") {
                ListItem(
                    content = { Text(stringResource(R.string.saved_new_folder)) },
                    leadingContent = { Icon(Symbols.Add, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(role = Role.Button) { naming = true },
                )
            }
            item("folders-are-local") {
                Text(
                    stringResource(R.string.saved_folders_are_local),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                )
            }
        }
    }
    if (naming) {
        SavedFolderNameDialog(
            title = stringResource(R.string.saved_new_folder),
            taken = library?.folders.orEmpty().map { it.name },
            onDismiss = { naming = false },
            onSave = { name ->
                naming = false
                points.onCreateFolder(account, name) { id ->
                    if (id != null) items.forEach { item -> points.onSetInFolder(account, item, id, true) }
                }
            },
        )
    }
}

@Composable
internal fun SavedFolderNameDialog(
    title: String,
    taken: List<String>,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    initial: String = "",
) {
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(initial, TextRange(initial.length)))
    }
    val name = field.text
    // The dialog asks for one thing: the keyboard is ready at once.
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val clean = cleanSavedFolderName(name)
    val nameTaken = savedFolderNameTaken(name, taken)
    val usable = clean.isNotEmpty() && !nameTaken
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = field,
                onValueChange = { field = it.copy(text = it.text.take(SAVED_FOLDER_NAME_LIMIT)) },
                label = { Text(stringResource(R.string.saved_folder_name)) },
                singleLine = true,
                isError = nameTaken,
                supportingText = if (nameTaken) {
                    { Text(stringResource(R.string.saved_folder_name_taken)) }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { if (usable) onSave(clean) }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        confirmButton = {
            TextButton(enabled = usable, onClick = { onSave(clean) }) { Text(stringResource(R.string.all_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.all_cancel)) }
        },
    )
}

internal fun cleanSavedFolderName(name: String): String = name.trim().replace(Regex("\\s+"), " ")

/** Two folders with one name, in any case, could not be told apart. */
internal fun savedFolderNameTaken(name: String, taken: List<String>): Boolean =
    taken.any { it.equals(cleanSavedFolderName(name), ignoreCase = true) }

/** As the store's own limit (SAVED_FOLDER_NAME_MAX_LENGTH). */
private const val SAVED_FOLDER_NAME_LIMIT = 50
private const val DELETED = "[deleted]"

/**
 * REFINE05_THE_FOLDER_SHEET_COUNTS_ONLY_WHAT_THE_FOLDER_SHOWS_V1: hidden communities and NSFW were
 * counted in "Add to folder" but not in the folder, which told a reader they were there.
 */
internal fun savedFolderShownSize(
    entries: List<io.github.brealorg.subshell.data.account.SavedLibraryUiEntry>,
    folderId: String,
    shows: (io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem) -> Boolean,
): Int = entries.count { folderId in it.folderIds && shows(it.item) }
