package io.github.brealorg.subshell.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem
import io.github.brealorg.subshell.data.account.SavedLibraryFilter
import io.github.brealorg.subshell.data.account.SavedLibraryKind
import io.github.brealorg.subshell.data.account.SavedLibraryUiFolder
import io.github.brealorg.subshell.ui.SavedLibraryEntryPoints
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.components.SavedFolderNameDialog
import io.github.brealorg.subshell.ui.components.SubshellSearchField
import io.github.brealorg.subshell.ui.symbols.Symbols

/** SAVEDLIBRARY01: the search over everything saved; it says what it covers until the list is whole. */
@Composable
internal fun SavedLibrarySearch(
    view: SavedLibraryView,
    onFocusChange: (Boolean) -> Unit,
    onFilterChange: (SavedLibraryFilter) -> Unit,
) {
    val focus = LocalFocusManager.current
    SubshellSearchField(
        fieldModifier = Modifier.onFocusChanged { onFocusChange(it.isFocused) },
        onSearch = { focus.clearFocus() },
        query = view.filter.query,
        onQueryChange = { onFilterChange(view.filter.copy(query = it)) },
        placeholder = pluralStringResource(R.plurals.saved_search_items, view.total, view.total),
        supportingText = if (view.library?.complete == false) {
            { Text(stringResource(R.string.saved_search_not_complete)) }
        } else {
            null
        },
    )
}

/** Folders on one line, what kind and which community on the next. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedLibraryChips(
    view: SavedLibraryView,
    accountStableId: String,
    library: SavedLibraryEntryPoints,
    communityLabel: (String) -> String,
    onFilterChange: (SavedLibraryFilter) -> Unit,
) {
    val filter = view.filter
    val folders = view.library?.folders.orEmpty()
    val focus = LocalFocusManager.current
    // Choosing is not typing: the keyboard goes, and does not come back when a sheet closes.
    fun choose(next: SavedLibraryFilter) {
        focus.clearFocus()
        onFilterChange(next)
    }
    var naming by rememberSaveable { mutableStateOf(false) }
    var choosingCommunity by rememberSaveable { mutableStateOf(false) }
    val newFolder: @Composable () -> Unit = {
        AssistChip(
            onClick = {
                focus.clearFocus()
                naming = true
            },
            label = { Text(stringResource(R.string.saved_new_folder)) },
            leadingIcon = { SavedChipIcon(Symbols.Add) },
        )
    }
    Column {
        // Until there is a folder, "New folder" needs no line of its own.
        if (folders.isNotEmpty()) {
            SavedChipRow {
                FilterChip(
                    selected = filter.folderId == null,
                    onClick = { choose(filter.copy(folderId = null)) },
                    label = { Text(stringResource(R.string.saved_all_folders)) },
                )
                folders.forEach { folder ->
                    FilterChip(
                        selected = filter.folderId == folder.id,
                        onClick = { choose(filter.copy(folderId = folder.id.takeIf { it != filter.folderId })) },
                        label = { Text(folder.name) },
                        leadingIcon = { SavedChipIcon(Symbols.Folder) },
                    )
                }
                newFolder()
            }
        }
        SavedChipRow {
            // SAVEDLIBRARY03_NEW_FOLDER_IS_NEVER_CUT_AT_THE_EDGE_V1: last on this line it sat half off the
            // screen of a phone (seen on the Pixel 11); first, it is always whole.
            if (folders.isEmpty()) newFolder()
            SavedLibraryKind.entries.forEach { kind ->
                FilterChip(
                    selected = filter.kind == kind,
                    onClick = { choose(filter.copy(kind = kind.takeIf { it != filter.kind })) },
                    label = {
                        Text(stringResource(if (kind == SavedLibraryKind.POSTS) R.string.all_posts else R.string.all_comments))
                    },
                )
            }
            FilterChip(
                selected = filter.community != null,
                onClick = {
                    focus.clearFocus()
                    if (filter.community == null) choosingCommunity = true else choose(filter.copy(community = null))
                },
                label = { Text(filter.community?.let(communityLabel) ?: stringResource(R.string.search_direct_community)) },
                trailingIcon = { SavedChipIcon(if (filter.community == null) Symbols.ArrowDropDown else Symbols.Close) },
            )
        }
    }
    if (naming) {
        SavedFolderNameDialog(
            title = stringResource(R.string.saved_new_folder),
            taken = folders.map { it.name },
            onDismiss = { naming = false },
            onSave = { name ->
                naming = false
                library.onCreateFolder(accountStableId, name) {}
            },
        )
    }
    if (choosingCommunity) {
        ModalBottomSheet(
            onDismissRequest = { choosingCommunity = false },
            sheetState = rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            ),
        ) {
            Text(
                stringResource(R.string.search_direct_community),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
            LazyColumn {
                items(view.communities, key = { (name, _) -> name.lowercase() }) { (name, count) ->
                    ListItem(
                        content = { Text(communityLabel(name)) },
                        supportingContent = { Text(pluralStringResource(R.plurals.saved_items, count, count)) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable(role = Role.Button) {
                            choosingCommunity = false
                            choose(filter.copy(community = name))
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SavedChipRow(chips: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { chips() }
}

@Composable
private fun SavedChipIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
}

/** The chosen folder: how much is in it, and Rename and Delete. */
@Composable
internal fun SavedFolderHeader(
    folder: SavedLibraryUiFolder,
    size: Int,
    otherNames: List<String>,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val focus = LocalFocusManager.current
    var menuOpen by remember { mutableStateOf(false) }
    var renaming by rememberSaveable(folder.id) { mutableStateOf(false) }
    var deleting by rememberSaveable(folder.id) { mutableStateOf(false) }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(folder.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                pluralStringResource(R.plurals.saved_items, size, size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box {
            IconButton(
                onClick = {
                    focus.clearFocus()
                    menuOpen = true
                },
            ) {
                Icon(Symbols.MoreVert, contentDescription = stringResource(R.string.saved_folder_options))
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.all_rename)) },
                    onClick = {
                        menuOpen = false
                        renaming = true
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.all_delete)) },
                    onClick = {
                        menuOpen = false
                        deleting = true
                    },
                )
            }
        }
    }
    if (renaming) {
        SavedFolderNameDialog(
            title = stringResource(R.string.saved_rename_folder),
            initial = folder.name,
            taken = otherNames,
            onDismiss = { renaming = false },
            onSave = { name ->
                renaming = false
                onRename(name)
            },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.saved_delete_folder_title, folder.name)) },
            text = { Text(stringResource(R.string.saved_delete_folder_text)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = false
                        onDelete()
                    },
                ) { Text(stringResource(R.string.all_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.all_cancel)) }
            },
        )
    }
}

/** Over a saved row: its folders, and what is different about it on Reddit. Nothing when neither. */
@Composable
internal fun SavedEntryCaption(view: SavedLibraryView, item: RedditSavedHistoryUiItem) {
    val entry = view.entry(item) ?: return
    // The open folder's own name is in its header, not again on every row.
    val names = view.library?.folders.orEmpty()
        .filter { it.id in entry.folderIds && it.id != view.filter.folderId }
        .map { it.name }
    val words = buildList {
        if (names.isNotEmpty()) add(names.joinToString(", "))
        if (entry.deletedOnReddit) add(stringResource(R.string.saved_deleted_on_reddit))
        if (entry.fromBackup) add(stringResource(R.string.saved_from_backup))
        if (!entry.listedByReddit) add(stringResource(R.string.saved_not_listed_by_reddit))
    }
    if (words.isEmpty()) return
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            if (names.isEmpty()) Symbols.Info else Symbols.Folder,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Text(
            words.joinToString(" · "),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A saved comment has no thread around it here, so its row carries what its menu does there. */
@Composable
internal fun SavedCommentMenu(item: RedditSavedHistoryUiItem.CommentItem, state: SubshellState) =
    CommentCardMenu(item.comment, state, savedItem = item)

/**
 * REFINE05_A_PROFILE_OR_SAVED_COMMENT_IS_SHARED_COPIED_AND_SWIPED_V1: a comment on a profile or in
 * Saved could not be shared or copied without opening its thread; its menu has both, as there.
 */
@Composable
internal fun CommentCardMenu(
    comment: io.github.brealorg.subshell.model.ProfileCommentFixture,
    state: SubshellState,
    savedItem: RedditSavedHistoryUiItem.CommentItem? = null,
) {
    var open by remember { mutableStateOf(false) }
    var copying by remember { mutableStateOf(false) }
    val saved = savedItem?.let(state::savedItemIsSaved) == true
    val link = io.github.brealorg.subshell.ui.canonicalRedditCommentUrl(comment.postId, comment.id)
    val context = androidx.compose.ui.platform.LocalContext.current
    val notices = io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState.current
    if (copying && link != null) {
        io.github.brealorg.subshell.ui.components.CopySheet(
            content = io.github.brealorg.subshell.ui.components.commentCopySheetContent(body = comment.body, redditLink = link),
            onDismiss = { copying = false },
        )
    }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Symbols.MoreVert, contentDescription = stringResource(R.string.feed_comment_options))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (link != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.feed_share_comment)) },
                    leadingIcon = { Icon(Symbols.Share, contentDescription = null) },
                    onClick = {
                        open = false
                        io.github.brealorg.subshell.ui.shareCommentLink(context, comment.postTitle, link, notices)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(io.github.brealorg.subshell.ui.components.COPY_MENU_ENTRY_LABEL)) },
                    leadingIcon = { Icon(Symbols.ContentCopy, contentDescription = null) },
                    onClick = {
                        open = false
                        copying = true
                    },
                )
            }
            if (savedItem != null && saved) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.saved_add_to_folder)) },
                    leadingIcon = { Icon(Symbols.Folder, contentDescription = null) },
                    onClick = {
                        open = false
                        state.savedFolderChoice = savedItem
                    },
                )
            }
            if (savedItem != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(if (saved) R.string.all_unsave_comment else R.string.all_save_comment)) },
                    leadingIcon = {
                        Icon(if (saved) Symbols.BookmarkFilled else Symbols.Bookmark, contentDescription = null)
                    },
                    onClick = {
                        open = false
                        state.setSaved(savedItem, !saved)
                    },
                )
            }
        }
    }
}

/**
 * REFINE03_SAVED_ITEMS_ARE_SELECTED_TOGETHER_V1: a long press on a saved row selects it, as in
 * Inbox. Watched in the initial pass, so the card's own tap, swipe and buttons keep working; once
 * the press is long, the rest of it is taken so the card does not open as well.
 */
@Composable
internal fun Modifier.selectOnLongPress(onLongPress: () -> Unit): Modifier {
    // SAVEDREVIEW01_A_LONG_PRESS_SURVIVES_A_RECOMPOSITION_V1: keyed on the lambda, the detector
    // started over whenever the row recomposed and dropped a press under way.
    val current = rememberUpdatedState(onLongPress)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                var over = false
                while (!over) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id }
                    over = change == null || change.changedToUp() || change.isConsumed ||
                        (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                }
                true
            }
            if (ended == null) {
                current.value()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }
}

/**
 * SAVEDSELECTION01_A_LONG_PRESS_ON_A_SAVED_ROW_ONLY_SELECTS_V1: a picture, video or link card in a
 * saved row has its own long press (media or link actions). Both timers ran out together, so a
 * long press on a picture selected the row and opened Media actions over it. Inside the row the
 * children wait for ever before calling a press long; their taps and TalkBack's actions stay, and
 * [selectOnLongPress] around the row, outside this, keeps Android's own timeout.
 */
@Composable
internal fun LongPressSelectsOnly(content: @Composable () -> Unit) {
    val base = LocalViewConfiguration.current
    val rowOnly = remember(base) { NoChildLongPress(base) }
    CompositionLocalProvider(LocalViewConfiguration provides rowOnly, content = content)
}

private class NoChildLongPress(base: ViewConfiguration) : ViewConfiguration by base {
    override val longPressTimeoutMillis: Long get() = NEVER_LONG_MILLIS

    private companion object {
        const val NEVER_LONG_MILLIS = 24L * 60 * 60 * 1000
    }
}

/** Over a saved row while items are selected: a tap selects or leaves it, nothing else opens. */
@Composable
internal fun SavedSelectionOverlay(selected: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.saved_select_item)
    Box(
        modifier = modifier
            .background(
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent,
            )
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics { contentDescription = label },
        // Over the avatar, as Gmail marks a selected row; at the end it covered the row's ⋮.
        contentAlignment = Alignment.TopStart,
    ) {
        Checkbox(
            checked = selected,
            onCheckedChange = null,
            modifier = Modifier
                .padding(start = 18.dp, top = 24.dp)
                .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small),
        )
    }
}

/**
 * SAVEDSELECTION01_THE_BAR_STAYS_BELOW_THE_TOP_PADDING_V1: a sticky header pins at the
 * list's very top, inside its top content padding. On You › Library the list runs under
 * the top bar and status bar, so the selection bar stuck there out of sight once the list
 * scrolled. This pushes the header down to where the content starts, and keeps it above
 * the rows that scroll under it (the header is only placed last once fully pinned).
 */
internal fun Modifier.stickyBelowTopPadding(listState: LazyListState, key: Any): Modifier =
    zIndex(1f).offset {
        val header = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        IntOffset(0, (-(header?.offset ?: 0)).coerceAtLeast(0))
    }

/** What the selected saved items can have done to them, above the list. */
@Composable
internal fun SavedSelectionBar(
    count: Int,
    allSelected: Boolean,
    folderName: String?,
    onClose: () -> Unit,
    onSelectAll: () -> Unit,
    onAddToFolder: () -> Unit,
    onRemoveFromFolder: () -> Unit,
    onUnsave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.material3.Surface(modifier = modifier, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(Symbols.Close, contentDescription = stringResource(R.string.comp_close))
            }
            Text(
                pluralStringResource(R.plurals.saved_selected_count, count, count),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onSelectAll) {
                Icon(
                    Symbols.SelectAll,
                    contentDescription = stringResource(if (allSelected) R.string.saved_select_none else R.string.saved_select_all),
                )
            }
            IconButton(onClick = onAddToFolder, enabled = count > 0) {
                Icon(Symbols.Folder, contentDescription = stringResource(R.string.saved_add_to_folder))
            }
            if (folderName != null) {
                IconButton(onClick = onRemoveFromFolder, enabled = count > 0) {
                    Icon(Symbols.FolderOff, contentDescription = stringResource(R.string.saved_remove_from_folder, folderName))
                }
            }
            IconButton(onClick = onUnsave, enabled = count > 0) {
                Icon(Symbols.BookmarkRemove, contentDescription = stringResource(R.string.all_unsave))
            }
        }
    }
}
