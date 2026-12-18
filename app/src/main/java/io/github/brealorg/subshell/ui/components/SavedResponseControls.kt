package io.github.brealorg.subshell.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.moderation.ModeratorSavedResponse
import io.github.brealorg.subshell.ui.symbols.Symbols

/**
 * SAVEDRESPONSES01_EVERY_MODERATOR_MESSAGE_HAS_SAVED_RESPONSES_V1: Reddit offers
 * saved responses in removal messages, Modmail replies and ban messages; the
 * removal form had them alone. The saved responses of the device, as the app
 * provides them to every moderator form.
 */
internal val LocalSavedResponses = staticCompositionLocalOf<SavedResponseActions?> { null }

/**
 * SAVEDRESPONSES01: one row for every moderator message: use a saved response
 * (the picker, with delete) and save the current text as one. [onUse] gets
 * the response's text as saved; the form fills its placeholders.
 */
@Composable
internal fun SavedResponseControls(
    savedResponses: SavedResponseActions,
    currentText: String,
    onUse: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    var saveTitle by remember { mutableStateOf<String?>(null) }
    var pickerOpen by remember { mutableStateOf(false) }
    // LOWUI6_SAVED_RESPONSE_DELETE_IS_CONFIRMED_V1 (OCB-163): the trash sits
    // next to the row that applies the response, and a delete is final.
    var pendingDelete by remember { mutableStateOf<ModeratorSavedResponse?>(null) }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(
            onClick = { pickerOpen = true },
            enabled = enabled && savedResponses.responses.isNotEmpty(),
        ) {
            Text(
                if (savedResponses.responses.isEmpty()) stringResource(R.string.all_no_saved_responses) else stringResource(R.string.all_use_saved_response),
            )
        }
        TextButton(
            onClick = { saveTitle = "" },
            enabled = enabled && currentText.isNotBlank(),
        ) {
            Text(stringResource(R.string.comp_save_as_response))
        }
    }
    if (pickerOpen) {
        AlertDialog(
            onDismissRequest = { pickerOpen = false },
            title = { Text(stringResource(R.string.comp_saved_responses)) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(savedResponses.responses, key = { it.id }) { response ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onUse(response.body)
                                    pickerOpen = false
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(response.title, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    response.body,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { pendingDelete = response }) {
                                Icon(Symbols.Delete, contentDescription = stringResource(R.string.comp_delete, response.title))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { pickerOpen = false }) { Text(stringResource(R.string.comp_close)) }
            },
        )
    }
    val deleting = pendingDelete
    if (deleting != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.comp_delete_2, deleting.title)) },
            text = { Text(stringResource(R.string.comp_this_saved_response_is_removed_from_this)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        savedResponses.onDelete(deleting.id)
                        pendingDelete = null
                    },
                ) { Text(stringResource(R.string.comp_delete_3)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.comp_cancel)) }
            },
        )
    }
    if (saveTitle != null) {
        SaveAsResponseDialog(
            title = saveTitle.orEmpty(),
            onTitleChange = { saveTitle = it },
            body = currentText,
            savedResponses = savedResponses,
            onClose = { saveTitle = null },
        )
    }
}
