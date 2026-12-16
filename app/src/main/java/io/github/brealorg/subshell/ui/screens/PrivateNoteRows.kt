package io.github.brealorg.subshell.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.UserTag
import io.github.brealorg.subshell.ui.components.ListCard
import io.github.brealorg.subshell.ui.components.SubshellSearchField
import io.github.brealorg.subshell.ui.components.UserTagChip
import io.github.brealorg.subshell.ui.symbols.Symbols

/**
 * REFINE03_PRIVATE_NOTES_ARE_LISTED_IN_THE_LIBRARY_V1: You › Library › Notes. The active account's
 * private notes and labels, by name; a search over name, label and note once there are a few.
 */
internal fun privateNotesMatching(tags: Map<String, UserTag>, query: String): List<Pair<String, UserTag>> {
    // NOTESREVIEW01_NO_FIELD_NO_SEARCH_V1: under the field's limit a search typed earlier would
    // filter the list with no field left to clear it.
    val asked = if (tags.size >= PRIVATE_NOTES_SEARCH_FROM) query else ""
    val words = asked.trim().lowercase().split(Regex("\\s+")).filter(String::isNotEmpty)
    return tags.entries
        .filter { (name, tag) ->
            val text = "$name ${tag.label} ${tag.note}".lowercase()
            words.all { it.removePrefix("u/") in text }
        }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.key })
        .map { it.key to it.value }
}

/** Above this many notes the list has a search field. */
internal const val PRIVATE_NOTES_SEARCH_FROM = 6

internal fun privateNoteItemKeys(state: SubshellState, query: String): List<String> = buildList {
    val tags = state.userTags
    if (tags.isEmpty()) {
        add("private-notes-empty")
        return@buildList
    }
    if (tags.size >= PRIVATE_NOTES_SEARCH_FROM) add("private-notes-search")
    val shown = privateNotesMatching(tags, query)
    if (shown.isEmpty()) add("private-notes-none-found")
    else addAll(shown.map { (name, _) -> "private-note-${name.lowercase()}" })
}

internal fun LazyListScope.privateNoteItems(
    state: SubshellState,
    query: String,
    onQueryChange: (String) -> Unit,
    onEdit: (String) -> Unit,
) {
    val tags = state.userTags
    if (tags.isEmpty()) {
        item("private-notes-empty") {
            EmptyProfileTab(
                stringResource(R.string.private_notes_empty_title),
                stringResource(R.string.private_notes_empty_text),
            )
        }
        return
    }
    if (tags.size >= PRIVATE_NOTES_SEARCH_FROM) {
        item("private-notes-search") {
            SubshellSearchField(
                query = query,
                onQueryChange = onQueryChange,
                placeholder = stringResource(R.string.private_notes_search),
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
        }
    }
    val shown = privateNotesMatching(tags, query)
    if (shown.isEmpty()) {
        item("private-notes-none-found") {
            EmptyProfileTab(
                stringResource(R.string.saved_nothing_found),
                stringResource(R.string.private_notes_none_found_text),
            )
        }
        return
    }
    items(shown, key = { (name, _) -> "private-note-${name.lowercase()}" }) { (name, tag) ->
        PrivateNoteRow(state, name, tag, onEdit = { onEdit(name) })
    }
}

@Composable
private fun PrivateNoteRow(state: SubshellState, name: String, tag: UserTag, onEdit: () -> Unit) {
    ListCard(
        headline = "u/$name",
        supporting = tag.note.trim().takeIf(String::isNotEmpty),
        supportingMaxLines = 3,
        onClick = onEdit,
        onClickLabel = stringResource(R.string.private_notes_edit),
        leading = if (tag.label.isNotEmpty()) {
            { UserTagChip(tag) }
        } else {
            null
        },
        trailing = {
            Column {
                IconButton(onClick = { state.openUser(name) }) {
                    Icon(Symbols.Person, contentDescription = stringResource(R.string.private_notes_open_profile, name))
                }
            }
        },
        modifier = Modifier.padding(vertical = 2.dp),
    )
}
