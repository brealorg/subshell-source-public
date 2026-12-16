package io.github.brealorg.subshell.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.offline.MAX_OFFLINE_SOURCES
import io.github.brealorg.subshell.offline.OFFLINE_SAVE_POST_COUNT
import io.github.brealorg.subshell.offline.OfflineChoices
import io.github.brealorg.subshell.offline.OfflineChoicesStore
import io.github.brealorg.subshell.offline.OfflineReadingController
import io.github.brealorg.subshell.offline.OfflineSaveScheduler
import io.github.brealorg.subshell.offline.OfflineSource
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.noticeInfo
import io.github.brealorg.subshell.ui.screens.shownName
import io.github.brealorg.subshell.ui.symbols.Symbols
import kotlinx.coroutines.launch

/**
 * REFINE03_A_COMMUNITY_OR_CUSTOM_FEED_IS_SAVED_FROM_ITS_MENU_V1: "Save for offline" and "Save every
 * night" in a feed's menu, as Offline reading's own list does it (the picker there lists only
 * joined communities). Saving every night turns Offline reading on when it was off.
 * [onSaveNow] replaces the save by hand (a main feed saves the sort it shows).
 */
@Composable
internal fun OfflineSourceMenuItems(
    state: SubshellState,
    source: OfflineSource,
    onDone: () -> Unit,
    onSaveNow: (() -> Unit)? = null,
    controllerOverride: OfflineReadingController? = null,
) {
    val context = LocalContext.current
    val controller = remember(context, controllerOverride) {
        controllerOverride ?: OfflineReadingController(context.applicationContext)
    }
    // The menu leaves composition as soon as it closes: the change and its Undo outlive it.
    val scope = io.github.brealorg.subshell.offline.removalScope
    val main = kotlinx.coroutines.Dispatchers.Main.immediate
    val name = source.shownName(state)
    val notices = LocalViewportErrorHostState.current
    val account = state.activeAccountId
    val revision by OfflineChoicesStore.revision.collectAsStateWithLifecycle()
    var choices by remember(account) { mutableStateOf<OfflineChoices?>(null) }
    LaunchedEffect(account, revision) { choices = controller.choices(account) }
    val current = choices
    val everyNight = current?.source(source.key)?.everyNight == true
    val full = !everyNight && (current?.nightly?.size ?: 0) >= MAX_OFFLINE_SOURCES
    HorizontalDivider()
    DropdownMenuItem(
        text = { Text(stringResource(R.string.feed_save_for_offline)) },
        leadingIcon = { Icon(Symbols.Download, contentDescription = null) },
        onClick = {
            onDone()
            if (onSaveNow != null) {
                onSaveNow()
            } else {
                OfflineSaveScheduler.enqueueSource(context, account, source, includeNsfw = state.showNsfwPosts)
                notices.noticeInfo(
                    UiText.Resource(R.string.offline_saving_title),
                    UiText.Resource(R.string.offline_saving, OFFLINE_SAVE_POST_COUNT),
                )
            }
        },
    )
    DropdownMenuItem(
        text = {
            Column {
                Text(stringResource(R.string.offline_save_every_night))
                if (full) {
                    Text(
                        stringResource(R.string.offline_every_night_full, MAX_OFFLINE_SOURCES),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        leadingIcon = { Icon(Symbols.Schedule, contentDescription = null) },
        trailingIcon = if (everyNight) {
            { Icon(Symbols.Check, contentDescription = null) }
        } else {
            null
        },
        enabled = current != null && !full,
        onClick = {
            onDone()
            val before = current ?: return@DropdownMenuItem
            scope.launch(main) {
                if (everyNight) {
                    val removed = controller.remove(account, source.key) ?: return@launch
                    controller.forgetCopyLater(account, source.key)
                    notices.noticeInfo(
                        UiText.Resource(R.string.offline_source_removed_title),
                        UiText.Plain(name),
                        UiText.Resource(R.string.comp_undo),
                    ) { scope.launch(main) { if (state.activeAccountId == account) controller.putBack(account, removed) } }
                } else {
                    controller.add(account, source)
                    if (!before.enabled) controller.setEnabled(account, true)
                    notices.noticeInfo(
                        UiText.Resource(R.string.offline_every_night_added),
                        UiText.Plain(name),
                    )
                }
            }
        },
    )
}
