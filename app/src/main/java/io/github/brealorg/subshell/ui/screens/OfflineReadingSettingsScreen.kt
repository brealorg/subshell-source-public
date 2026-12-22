package io.github.brealorg.subshell.ui.screens

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.noticeInfo
import io.github.brealorg.subshell.data.RedditMainFeed
import io.github.brealorg.subshell.data.account.CustomFeedSummary
import io.github.brealorg.subshell.data.account.CustomFeedsUiState
import io.github.brealorg.subshell.media.formatVideoMediaCacheBytes
import io.github.brealorg.subshell.offline.MAX_OFFLINE_SOURCES
import io.github.brealorg.subshell.offline.OFFLINE_IMAGE_STORE_MAX_BYTES
import io.github.brealorg.subshell.offline.OFFLINE_POST_COUNTS
import io.github.brealorg.subshell.offline.OfflineChoices
import io.github.brealorg.subshell.offline.OfflineChoicesStore
import io.github.brealorg.subshell.offline.OfflineKeep
import io.github.brealorg.subshell.offline.OfflineProblem
import io.github.brealorg.subshell.offline.OfflineReadingController
import io.github.brealorg.subshell.offline.OfflineSource
import io.github.brealorg.subshell.offline.OfflineSourceKind
import io.github.brealorg.subshell.offline.OfflineWait
import io.github.brealorg.subshell.offline.communityOfflineSource
import io.github.brealorg.subshell.offline.customFeedOfflineSource
import io.github.brealorg.subshell.offline.mainFeedOfflineSource
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.components.RouteTopBar
import io.github.brealorg.subshell.ui.components.offlineTimeLabel
import io.github.brealorg.subshell.ui.components.rememberRouteTopBarScrollBehavior
import io.github.brealorg.subshell.ui.symbols.Symbols
import kotlinx.coroutines.launch

/** What Settings needs from outside itself for the offline page. */
internal data class OfflineReadingRuntime(
    val customFeedsState: CustomFeedsUiState = CustomFeedsUiState(),
    val onLoadCustomFeeds: (accountStableId: String, force: Boolean) -> Unit = { _, _ -> },
    val onOpenSource: (OfflineSource) -> Unit = {},
)

/**
 * OFFLINENIGHT04_WHAT_IS_SAVED_IS_ONE_PAGE_V1: Settings › Media & links › Offline reading. What is
 * saved every night, when each was saved or why not, how long it is kept and the space it takes. A
 * source opens its feed, which shows the copy when Reddit cannot be reached.
 */
@Composable
internal fun OfflineReadingSettingsScreen(
    state: SubshellState,
    runtime: OfflineReadingRuntime,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    controllerOverride: OfflineReadingController? = null,
) {
    val context = LocalContext.current
    val controller = remember(context, controllerOverride) {
        controllerOverride ?: OfflineReadingController(context.applicationContext)
    }
    val scope = rememberCoroutineScope()
    val account = state.activeAccountId
    val signedIn = state.activeAccountIsAuthenticated
    val revision by OfflineChoicesStore.revision.collectAsStateWithLifecycle()
    var choices by remember(account) { mutableStateOf(OfflineChoices()) }
    var usedBytes by remember(account) { mutableStateOf<Long?>(null) }
    LaunchedEffect(account, revision) {
        controller.choices(account)?.let { choices = it }
    }
    val shownNames = choices.sources.associate { it.key to it.shownName(state) }
    val notices = LocalViewportErrorHostState.current
    // OFFLINEREVIEW02_UNDO_OUTLIVES_THE_PAGE_V1: the notice stays after the page is left, so its Undo
    // runs outside the page's scope, and only for the account that removed the source.
    val putBackLater: (String, suspend () -> Unit) -> Unit = { removedBy, putBack ->
        if (state.activeAccountId == removedBy) {
            val _ = io.github.brealorg.subshell.offline.removalScope.launch { putBack() }
        }
    }
    // REFINE01_A_REMOVED_SOURCE_CAN_BE_PUT_BACK_V1: off the list at once, its copy only after Undo's window.
    val removeWithUndo: (String) -> Unit = { key ->
        scope.launch {
            val removed = controller.remove(account, key) ?: return@launch
            controller.forgetCopyLater(account, key)
            notices.noticeInfo(
                title = UiText.Resource(R.string.offline_source_removed_title),
                message = UiText.Plain(shownNames[key] ?: removed.label.ifBlank { removed.id }),
                action = UiText.Resource(R.string.comp_undo),
            ) { putBackLater(account) { controller.putBack(account, removed) } }
        }
    }
    // REFINE03_A_SAVED_COPY_CAN_BE_OPENED_ON_PURPOSE_V1: the copy itself, whether or not Reddit answers.
    val openCopy: (OfflineSource) -> Unit = { source ->
        scope.launch {
            val copy = controller.copy(account, source.key)
            if (copy == null || state.activeAccountId != account) {
                notices.noticeInfo(
                    title = UiText.Resource(R.string.offline_copy_gone),
                    message = UiText.Plain(shownNames[source.key] ?: source.id),
                )
                return@launch
            }
            io.github.brealorg.subshell.offline.OfflineCopiesShown.choose(account, source.key, copy)
            runtime.onOpenSource(source)
        }
    }
    // In the feed sheet a tray notice would sit under the sheet, unseen: what is unticked there is
    // only taken off the list (ticking it again brings it back as it was), and the notice with
    // Undo comes when the sheet closes, for all of them at once.
    val uncheckedInSheet = remember(account) { mutableStateMapOf<String, Pair<OfflineSource, String>>() }
    val closeSheet: () -> Unit = {
        val removed = uncheckedInSheet.values.toList()
        uncheckedInSheet.clear()
        if (removed.isNotEmpty()) {
            removed.forEach { (source, _) -> controller.forgetCopyLater(account, source.key) }
            notices.noticeInfo(
                title = UiText.Resource(R.string.offline_source_removed_title),
                message = UiText.Plain(removed.joinToString(", ") { it.second }),
                action = UiText.Resource(R.string.comp_undo),
            ) { putBackLater(account) { removed.forEach { (source, _) -> controller.putBack(account, source) } } }
        }
    }
    DisposableEffect(account) {
        onDispose {
            uncheckedInSheet.values.forEach { (source, _) -> controller.forgetCopyLater(account, source.key) }
        }
    }
    val savedTimes = choices.sources.map { it.key to it.savedAtEpochMillis }
    val saving by remember(controller) { controller.saving() }.collectAsStateWithLifecycle(initialValue = false)
    val waitingForConnection by remember(controller) { controller.waitingForConnection() }
        .collectAsStateWithLifecycle(initialValue = false)
    LaunchedEffect(account, savedTimes, saving) { usedBytes = controller.sizeBytes(account) }
    var keepDialog by rememberSaveable { mutableStateOf(false) }
    var removeDialog by rememberSaveable { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf(false) }

    val routeTopBarScroll = rememberRouteTopBarScrollBehavior()
    Column(modifier.fillMaxSize().nestedScroll(routeTopBarScroll.nestedScrollConnection)) {
        RouteTopBar(
            title = { Text(stringResource(R.string.offline_reading_title)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Symbols.ArrowBack, contentDescription = stringResource(R.string.sw_back))
                }
            },
            scrollBehavior = routeTopBarScroll,
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("offline-about") {
                SupportingText(stringResource(if (signedIn) R.string.offline_reading_about else R.string.offline_sign_in_to_save))
            }
            item("offline-switch") {
                OfflineCard {
                    NotificationTypeRow(
                        title = stringResource(R.string.offline_every_night),
                        description = stringResource(R.string.offline_every_night_description),
                        checked = choices.enabled && signedIn,
                        enabled = signedIn,
                        onCheckedChange = { enabled ->
                            scope.launch { controller.setEnabled(account, enabled) }
                            if (enabled && choices.nightly.isEmpty()) picker = true
                        },
                    )
                    NotificationTypeDivider()
                    OfflineActionRow(
                        title = stringResource(R.string.offline_keep_for),
                        description = stringResource(choices.keep.labelRes),
                        enabled = signedIn,
                        onClick = { keepDialog = true },
                    )
                }
            }
            item("offline-nightly-title") {
                OfflineHeading(stringResource(R.string.offline_sources_title, choices.nightly.size, MAX_OFFLINE_SOURCES))
            }
            if (choices.enabled && choices.waitingFor.isNotEmpty() && !saving) {
                item("offline-waiting") { SupportingText(stringResource(choices.waitingFor.labelRes())) }
            } else if (waitingForConnection && !saving) {
                item("offline-waiting") { SupportingText(stringResource(R.string.all_waiting_for_a_connection)) }
            }
            item("offline-nightly") {
                OfflineCard {
                    choices.nightly.forEach { source ->
                        OfflineSourceRow(
                            source = source,
                            name = source.shownName(state),
                            saving = saving,
                            onOpen = { runtime.onOpenSource(source) }.takeUnless { source.isHiddenBy(state) },
                            onOpenCopy = { openCopy(source) }.takeUnless { source.isHiddenBy(state) },
                            onPostCount = { count -> scope.launch { controller.setPostCount(account, source.key, count) } },
                            onRemove = { removeWithUndo(source.key) },
                        )
                        NotificationTypeDivider()
                    }
                    OfflineActionRow(
                        title = stringResource(R.string.offline_choose_sources),
                        description = stringResource(R.string.offline_choose_sources_description),
                        enabled = signedIn,
                        onClick = { picker = true },
                    )
                    if (choices.nightly.isNotEmpty()) {
                        NotificationTypeDivider()
                        OfflineActionRow(
                            title = stringResource(R.string.offline_save_now),
                            description = stringResource(if (saving) R.string.offline_saving_title else R.string.offline_save_now_description),
                            enabled = signedIn && !saving,
                            onClick = { scope.launch { controller.saveNow(account) } },
                        )
                    }
                }
            }
            val byHand = choices.sources.filterNot(OfflineSource::everyNight)
            if (byHand.isNotEmpty()) {
                item("offline-by-hand-title") { OfflineHeading(stringResource(R.string.offline_by_hand_title)) }
                item("offline-by-hand") {
                    OfflineCard {
                        byHand.forEachIndexed { index, source ->
                            if (index > 0) NotificationTypeDivider()
                            OfflineSourceRow(
                                source = source,
                                name = source.shownName(state),
                                saving = false,
                                // REFINE05_A_HIDDEN_COMMUNITY_SAVED_BY_HAND_DOES_NOT_OPEN_V1: as its nightly row.
                                onOpen = { runtime.onOpenSource(source) }.takeUnless { source.isHiddenBy(state) },
                                onOpenCopy = { openCopy(source) }.takeUnless { source.isHiddenBy(state) },
                                onPostCount = null,
                                onRemove = { removeWithUndo(source.key) },
                            )
                        }
                    }
                }
            }
            item("offline-space-title") { OfflineHeading(stringResource(R.string.all_storage)) }
            item("offline-space") {
                val used = usedBytes
                OfflineCard {
                    ListItem(
                        content = { Text(stringResource(R.string.offline_space_used)) },
                        supportingContent = {
                            Text(used?.let { formatVideoMediaCacheBytes(it) } ?: stringResource(R.string.all_checking_saved_images))
                        },
                        trailingContent = {
                            TextButton(enabled = (used ?: 0L) > 0L, onClick = { removeDialog = true }) {
                                Text(stringResource(R.string.offline_remove_all))
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    )
                }
            }
            item("offline-rule") {
                SupportingText(
                    stringResource(
                        R.string.offline_rule,
                        stringResource(choices.keep.labelRes),
                        formatVideoMediaCacheBytes(OFFLINE_IMAGE_STORE_MAX_BYTES),
                    ),
                )
            }
        }
    }

    if (keepDialog) {
        SettingsSingleChoiceDialog(
            title = stringResource(R.string.offline_keep_for),
            options = OfflineKeep.entries,
            selected = choices.keep,
            label = { stringResource(it.labelRes) },
            onSelect = { keep ->
                keepDialog = false
                scope.launch { controller.setKeep(account, keep) }
            },
            onDismiss = { keepDialog = false },
        )
    }
    if (removeDialog) {
        AlertDialog(
            onDismissRequest = { removeDialog = false },
            title = { Text(stringResource(R.string.offline_remove_all_question)) },
            text = { Text(stringResource(R.string.offline_remove_all_detail)) },
            confirmButton = {
                TextButton(onClick = {
                    removeDialog = false
                    scope.launch {
                        controller.removeAllSaved(account)
                        usedBytes = controller.sizeBytes(account)
                    }
                }) { Text(stringResource(R.string.offline_remove_all)) }
            },
            dismissButton = { TextButton(onClick = { removeDialog = false }) { Text(stringResource(R.string.set_cancel)) } },
        )
    }
    if (picker && signedIn) {
        OfflineSourcePicker(
            state = state,
            runtime = runtime,
            controller = controller,
            choices = choices,
            onAdd = { source ->
                val unchecked = uncheckedInSheet.remove(source.key)?.first
                scope.launch { if (unchecked != null) controller.putBack(account, unchecked) else controller.add(account, source) }
            },
            onRemove = { key ->
                val name = shownNames[key]
                scope.launch {
                    val removed = controller.remove(account, key) ?: return@launch
                    uncheckedInSheet[key] = removed to (name ?: removed.label.ifBlank { removed.id })
                }
            },
            onDismiss = {
                picker = false
                closeSheet()
            },
        )
    }
}

@Composable
private fun OfflineSourceRow(
    source: OfflineSource,
    name: String,
    saving: Boolean,
    onOpen: (() -> Unit)?,
    onPostCount: ((Int) -> Unit)?,
    onRemove: () -> Unit,
    onOpenCopy: (() -> Unit)? = null,
) {
    var menu by remember { mutableStateOf(false) }
    ListItem(
        content = { Text(name) },
        supportingContent = { Text(offlineSourceStatus(source, saving)) },
        trailingContent = {
            IconButton(onClick = { menu = true }) {
                Icon(Symbols.MoreVert, contentDescription = stringResource(R.string.offline_source_options, name))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (onOpenCopy != null && source.savedAtEpochMillis != null && source.savedPosts > 0) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.offline_open_saved_copy)) },
                        leadingIcon = { Icon(Symbols.CloudOff, contentDescription = null) },
                        onClick = {
                            menu = false
                            onOpenCopy()
                        },
                    )
                }
                if (onPostCount != null) {
                    OFFLINE_POST_COUNTS.forEach { count ->
                        DropdownMenuItem(
                            text = { Text(pluralStringResource(R.plurals.offline_post_count, count, count)) },
                            trailingIcon = { if (source.postCount == count) Icon(Symbols.Check, contentDescription = null) },
                            onClick = {
                                menu = false
                                onPostCount(count)
                            },
                        )
                    }
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.offline_remove)) },
                    onClick = {
                        menu = false
                        onRemove()
                    },
                )
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = if (onOpen == null) {
            Modifier
        } else {
            Modifier.clickable(onClickLabel = stringResource(R.string.offline_open_source, name), onClick = onOpen)
        },
    )
}

/** When the source was saved and how much of it, or what it is doing, or why it was not. */
@Composable
internal fun offlineSourceStatus(source: OfflineSource, saving: Boolean): String {
    val context = LocalContext.current
    val pending = source.pending
    val saved = source.savedAtEpochMillis?.let { savedAt ->
        pluralStringResource(
            R.plurals.offline_source_saved,
            source.savedPosts,
            offlineTimeLabel(context, savedAt),
            source.savedPosts,
        )
    }
    return when {
        saving && pending != null ->
            pluralStringResource(R.plurals.offline_progress, pending.total, pending.total - pending.postIds.size, pending.total)
        source.problem != null -> listOfNotNull(saved, stringResource(source.problem.labelRes)).joinToString("\n")
        saved == null -> pluralStringResource(R.plurals.offline_source_not_saved, source.postCount, source.postCount)
        else -> saved
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OfflineSourcePicker(
    state: SubshellState,
    runtime: OfflineReadingRuntime,
    controller: OfflineReadingController,
    choices: OfflineChoices,
    onAdd: (OfflineSource) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val account = state.activeAccountId
    var joined by remember(account) { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(account) {
        runtime.onLoadCustomFeeds(account, false)
        joined = controller.joinedCommunities(account)
    }
    val feeds: List<CustomFeedSummary> = runtime.customFeedsState.takeIf { it.accountStableId == account }?.feeds.orEmpty()
    // A community the reader hid is not named here either (PRIVACY: it may need the device unlock).
    val communities = joined.filterNot(state::isCommunityHidden)
    val full = choices.nightly.size >= MAX_OFFLINE_SOURCES
    @Composable
    fun Choice(source: OfflineSource) {
        val chosen = choices.source(source.key)?.everyNight == true
        ListItem(
            content = { Text(source.shownName(state)) },
            trailingContent = { Checkbox(checked = chosen, enabled = chosen || !full, onCheckedChange = null) },
            enabled = chosen || !full,
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.toggleable(
                value = chosen,
                enabled = chosen || !full,
                role = Role.Checkbox,
                onValueChange = { choose -> if (choose) onAdd(source) else onRemove(source.key) },
            ),
        )
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            Text(
                stringResource(R.string.offline_sources_title, choices.nightly.size, MAX_OFFLINE_SOURCES),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 16.dp).semantics { heading() },
            )
            LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)) {
                items(RedditMainFeed.entries.map(::mainFeedOfflineSource), key = { it.key }) { Choice(it) }
                if (feeds.isNotEmpty()) {
                    item("picker-feeds") { PickerHeading(stringResource(R.string.offline_custom_feeds)) }
                    items(feeds.map(::customFeedOfflineSource).distinctBy { it.key }, key = { it.key }) { Choice(it) }
                }
                if (communities.isNotEmpty()) {
                    item("picker-communities") { PickerHeading(stringResource(R.string.offline_communities)) }
                    items(communities.map(::communityOfflineSource).distinctBy { it.key }, key = { it.key }) { Choice(it) }
                }
            }
        }
    }
}

@Composable
private fun PickerHeading(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
)

@Composable
private fun OfflineHeading(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(start = 4.dp, top = 8.dp).semantics { heading() },
)

@Composable
private fun SupportingText(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = 4.dp),
)

@Composable
private fun OfflineCard(content: @Composable () -> Unit) = Surface(
    modifier = Modifier.fillMaxWidth(),
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainerLow,
) { Column(Modifier.fillMaxWidth()) { content() } }

@Composable
private fun OfflineActionRow(title: String, description: String, enabled: Boolean, onClick: () -> Unit) = ListItem(
    content = { Text(title) },
    supportingContent = { Text(description) },
    enabled = enabled,
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    modifier = Modifier.heightIn(min = 56.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
)

private fun OfflineSource.isHiddenBy(state: SubshellState): Boolean =
    kind == OfflineSourceKind.COMMUNITY && state.isCommunityHidden(id)

@Composable
internal fun OfflineSource.shownName(state: SubshellState): String = when (kind) {
    OfflineSourceKind.MAIN_FEED -> stringResource(
        when (id) {
            RedditMainFeed.POPULAR.name -> R.string.source_feed_popular
            RedditMainFeed.ALL.name -> R.string.source_feed_all
            else -> R.string.source_feed_home
        },
    )
    OfflineSourceKind.COMMUNITY ->
        if (state.isCommunityHidden(id)) stringResource(R.string.offline_hidden_community) else state.subredditLabel(id)
    OfflineSourceKind.CUSTOM_FEED -> label.ifBlank { id.trim('/').substringAfterLast('/') }
}

@get:StringRes
internal val OfflineKeep.labelRes: Int
    get() = when (this) {
        OfflineKeep.ONE_DAY -> R.string.offline_keep_one_day
        OfflineKeep.THREE_DAYS -> R.string.offline_keep_three_days
        OfflineKeep.WEEK -> R.string.offline_keep_week
        OfflineKeep.MONTH -> R.string.offline_keep_month
    }

@get:StringRes
private val OfflineProblem.labelRes: Int
    get() = when (this) {
        OfflineProblem.NO_CONNECTION -> R.string.offline_problem_connection
        OfflineProblem.RATE_LIMIT -> R.string.offline_problem_rate_limit
        OfflineProblem.SIGN_IN -> R.string.offline_problem_sign_in
        OfflineProblem.NOT_AVAILABLE -> R.string.offline_problem_not_available
        OfflineProblem.REDDIT -> R.string.offline_problem_reddit
    }

@StringRes
private fun Set<OfflineWait>.labelRes(): Int = when {
    size > 1 -> R.string.offline_waiting_both
    OfflineWait.WIFI in this -> R.string.offline_waiting_wifi
    else -> R.string.offline_waiting_charging
}
