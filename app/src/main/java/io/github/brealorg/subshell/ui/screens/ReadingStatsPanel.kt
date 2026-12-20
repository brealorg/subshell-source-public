package io.github.brealorg.subshell.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.account.CommunityMembershipAction
import io.github.brealorg.subshell.data.account.CommunityMembershipPhase
import io.github.brealorg.subshell.data.account.CommunityMembershipUiState
import io.github.brealorg.subshell.data.account.RedditSubscriptionsUiState
import io.github.brealorg.subshell.data.reading.CommunityReading
import io.github.brealorg.subshell.data.reading.READING_STATS_SUGGESTION_MIN_DAYS
import io.github.brealorg.subshell.data.reading.READING_STATS_WINDOW_DAYS
import io.github.brealorg.subshell.data.reading.READING_WEEK_DAYS
import io.github.brealorg.subshell.data.reading.READING_YEAR_MONTHS
import io.github.brealorg.subshell.data.reading.ReadingKeep
import io.github.brealorg.subshell.data.reading.ReadingPeriod
import io.github.brealorg.subshell.data.reading.ReadingStats
import io.github.brealorg.subshell.data.reading.ReadingSummary
import io.github.brealorg.subshell.data.reading.ReadingView
import io.github.brealorg.subshell.data.reading.hasEarlierThan
import io.github.brealorg.subshell.data.reading.inMonth
import io.github.brealorg.subshell.data.reading.lastDays
import io.github.brealorg.subshell.data.reading.onDay
import io.github.brealorg.subshell.data.reading.twelveMonths
import io.github.brealorg.subshell.data.reading.weekChangePercent
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.UiText
import io.github.brealorg.subshell.ui.app.onDisk
import io.github.brealorg.subshell.ui.app.resetReadingStatsRecorder
import io.github.brealorg.subshell.ui.components.CommunityAvatar
import io.github.brealorg.subshell.ui.components.RouteTopBar
import io.github.brealorg.subshell.ui.components.SegmentedChoiceRow
import io.github.brealorg.subshell.ui.components.accentFor
import io.github.brealorg.subshell.ui.components.rememberRouteTopBarScrollBehavior
import io.github.brealorg.subshell.ui.symbols.Symbols
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * ISSUE268_SUGGESTIONS_HIDE_OR_LEAVE_V1: the signed-in account's Reddit
 * subscriptions and its Leave action, for the communities it never opens.
 * [subscribedNames] is null while they are not known (signed out, loading).
 */
internal data class ReadingStatsCommunities(
    val subscribedNames: List<String>? = null,
    val leavingName: String? = null,
    val leaveFailedName: String? = null,
    val onLeave: (String) -> Unit = {},
)

internal val LocalReadingStatsCommunities = staticCompositionLocalOf { ReadingStatsCommunities() }

/** Subscriptions only when Reddit's list for this signed-in account is loaded. */
internal fun readingStatsCommunities(
    accountStableId: String,
    authenticated: Boolean,
    subscriptions: RedditSubscriptionsUiState,
    membership: CommunityMembershipUiState,
    onChangeMembership: (String, String, CommunityMembershipAction) -> Unit,
): ReadingStatsCommunities {
    if (!authenticated || subscriptions.accountStableId != accountStableId || !subscriptions.loaded) {
        return ReadingStatsCommunities()
    }
    val leave = membership.takeIf {
        it.accountStableId == accountStableId && it.action == CommunityMembershipAction.LEAVE
    }
    return ReadingStatsCommunities(
        subscribedNames = subscriptions.communities.map { it.name },
        leavingName = leave?.takeIf {
            it.phase == CommunityMembershipPhase.SENDING ||
                it.phase == CommunityMembershipPhase.AUTHORIZING ||
                it.phase == CommunityMembershipPhase.AWAITING_CALLBACK
        }?.communityName,
        leaveFailedName = leave?.takeIf {
            it.phase == CommunityMembershipPhase.FAILED ||
                it.phase == CommunityMembershipPhase.AUTHORIZATION_REQUIRED
        }?.communityName,
        onLeave = { name -> onChangeMembership(accountStableId, name, CommunityMembershipAction.LEAVE) },
    )
}

/** Rows shown before "Show all". */
internal const val READING_STATS_COMMUNITY_ROWS = 5

/** "1 h 5 min", "12 min", "under a minute". */
internal fun readingDurationLabel(seconds: Long): UiText {
    val minutes = seconds / 60L
    return when {
        minutes < 1L -> UiText.Resource(R.string.reading_under_a_minute)
        minutes < 60L -> UiText.Resource(R.string.reading_minutes, minutes)
        minutes % 60L == 0L -> UiText.Resource(R.string.reading_hours, minutes / 60L)
        else -> UiText.Resource(R.string.reading_hours_minutes, minutes / 60L, minutes % 60L)
    }
}

internal fun readingCountsLabel(opens: Int, postOpens: Int): UiText {
    val parts = listOfNotNull(
        opens.takeIf { it > 0 }?.let { UiText.Plural(R.plurals.reading_visits, it, it) },
        postOpens.takeIf { it > 0 }?.let { UiText.Plural(R.plurals.reading_posts, it, it) },
    )
    return when (parts.size) {
        0 -> UiText.Plain("")
        1 -> parts[0]
        else -> UiText.Resource(R.string.join_middot, parts[0], parts[1])
    }
}

/**
 * The subscribed communities "Your reading" suggests hiding or leaving:
 * none opened (page or post) in the summary's days, not already hidden.
 * Empty until recording has run [READING_STATS_SUGGESTION_MIN_DAYS] days.
 */
internal fun readingSuggestions(
    summary: ReadingSummary,
    subscribedNames: List<String>,
    isHidden: (String) -> Boolean,
): List<String> =
    if (!summary.suggestionsReady) {
        emptyList()
    } else {
        subscribedNames
            .filterNot { name -> summary.hasRead(name) || isHidden(name) }
            .distinctBy(String::lowercase)
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

internal enum class ReadingRowKind { HOME, COMMUNITY, HIDDEN }

/** One row under the chart. [name] is set for a community only. */
internal data class ReadingRow(
    val kind: ReadingRowKind,
    val name: String?,
    val seconds: Long,
    val opens: Int,
    val postOpens: Int,
)

/**
 * The Home feed and the communities, most time first. READINGPAGE01_HIDDEN_COMMUNITIES_ARE_NOT_NAMED_V1:
 * hidden communities are one row without names; the list of them may sit behind the device unlock.
 */
internal fun readingRows(
    homeSeconds: Long,
    communities: List<CommunityReading>,
    isHidden: (String) -> Boolean,
): List<ReadingRow> {
    val (hidden, shown) = communities.partition { isHidden(it.communityName) }
    return buildList {
        if (homeSeconds > 0L) add(ReadingRow(ReadingRowKind.HOME, null, homeSeconds, 0, 0))
        shown.mapTo(this) { ReadingRow(ReadingRowKind.COMMUNITY, it.communityName, it.seconds, it.opens, it.postOpens) }
        if (hidden.isNotEmpty()) {
            add(
                ReadingRow(
                    ReadingRowKind.HIDDEN,
                    null,
                    hidden.sumOf(CommunityReading::seconds),
                    hidden.sumOf(CommunityReading::opens),
                    hidden.sumOf(CommunityReading::postOpens),
                ),
            )
        }
    }.sortedByDescending(ReadingRow::seconds)
}

/** The counts on the page and the chart they were read for. */
private data class ShownReading(val summary: ReadingSummary, val view: ReadingView, val yearsBack: Int)

/**
 * ISSUE268_YOUR_READING_PAGE_V1 (#268), moved by READINGPAGE01 (owner 2026-12-19) from You › Library to
 * Settings › Usage. Where the time goes by day and community, and which subscriptions are never
 * opened, from counts kept on this device only.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UsageScreen(
    state: SubshellState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val store = ReadingStats.store(LocalContext.current)
    LaunchedEffect(store) { store.onDisk { load() } }
    val enabled by store.enabled.collectAsStateWithLifecycle()
    val revision by store.revision.collectAsStateWithLifecycle()
    val account = state.activeAccountId
    var confirmDelete by rememberSaveable { mutableStateOf<String?>(null) }
    val keep by store.keep.collectAsStateWithLifecycle()
    var choosingKeep by rememberSaveable { mutableStateOf(false) }
    var shorterKeep by rememberSaveable { mutableStateOf<String?>(null) }
    var chosenView by rememberSaveable { mutableStateOf(ReadingView.WEEK.name) }
    // With 30 days kept, a year of bars would be one or two.
    val views = ReadingView.entries.filter { it != ReadingView.YEAR || keep != ReadingKeep.DAYS_30 }
    val askedView = views.firstOrNull { it.name == chosenView } ?: ReadingView.WEEK
    var askedYearsBack by rememberSaveable { mutableIntStateOf(0) }
    // The first day of the chosen bar: a day, or a month in the year view.
    var chosenDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var showAll by rememberSaveable { mutableStateOf(false) }
    // PRERELEASE01_UNREADABLE_COUNTS_CAN_BE_CLEARED_V1 (review before 1.0.10): read again on
    // every return to the app, so "try again after unlocking" can come true by itself.
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumes += 1 }
    // What is shown stays until the asked months are read, so the chart does not blink.
    val shown by produceState<ShownReading?>(null, account, revision, resumes, askedView, askedYearsBack) {
        value = withContext(Dispatchers.IO) {
            val year = askedYearsBack.takeIf { askedView == ReadingView.YEAR }
            ShownReading(store.summary(account, yearsBack = year, everything = false), askedView, askedYearsBack)
        }
    }
    val summary = shown?.summary
    val view = shown?.view ?: askedView
    val yearsBack = shown?.yearsBack ?: askedYearsBack
    // YOUAUDIT01_READING_BELONGS_TO_ITS_ACCOUNT_V1: another account's summary is not shown
    // while the new one is read.
    val current = summary?.takeIf { enabled == true && it.accountStableId == account }
    val period = remember(current, view, yearsBack) {
        current?.takeUnless { it.unreadable }?.let { counts ->
            when (view) {
                ReadingView.WEEK -> counts.lastDays(READING_WEEK_DAYS)
                ReadingView.MONTH -> counts.lastDays(READING_STATS_WINDOW_DAYS)
                ReadingView.YEAR -> counts.twelveMonths(yearsBack)
            }
        }
    }
    val selectedDay = chosenDay?.takeIf { day -> period?.slots?.any { it.epochDay == day && it.seconds != null } == true }
    val rows = if (current == null || period == null) {
        emptyList()
    } else {
        val day = selectedDay?.let { if (view == ReadingView.YEAR) current.inMonth(it) else current.onDay(it) }
        readingRows(
            homeSeconds = day?.homeSeconds ?: period.homeSeconds,
            communities = day?.communities ?: period.communities,
            isHidden = state::isCommunityHidden,
        )
    }

    val shownRows = if (showAll) rows else rows.take(READING_STATS_COMMUNITY_ROWS)
    val communities = LocalReadingStatsCommunities.current

    // READINGPAGE01_THE_PLACE_WAITS_FOR_THE_COUNTS_V1: the list is first drawn with its rows, so the
    // kept place still exists when the reader comes back from a community.
    val listState = rememberLazyListState()
    val topBarScroll = rememberRouteTopBarScrollBehavior()
    Column(modifier.fillMaxSize().nestedScroll(topBarScroll.nestedScrollConnection)) {
        RouteTopBar(
            title = { Text(stringResource(R.string.set_usage)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Symbols.ArrowBack, contentDescription = stringResource(R.string.sw_back))
                }
            },
            scrollBehavior = topBarScroll,
        )
        if (enabled == false || current != null) LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
        ) {
            item("reading-switch") {
                ReadingCard {
                    // READINGPAGE01_TURNING_OFF_ALWAYS_ASKS_V1: the switch in Settings deleted every
                    // count without a question; this is the only switch now.
                    NotificationTypeRow(
                        title = stringResource(R.string.reading_count_switch),
                        description = stringResource(
                            if (enabled == true) {
                                R.string.all2_counted_only_on_this_device_opens_and
                            } else {
                                R.string.all2_see_where_your_time_goes_and_which
                            },
                        ),
                        checked = enabled == true,
                        enabled = enabled != null,
                        onCheckedChange = { on ->
                            if (on) {
                                resetReadingStatsRecorder(store)
                                store.onDisk { setEnabled(true) }
                            } else {
                                confirmDelete = "off"
                            }
                        },
                    )
                    if (enabled == true) {
                        ListItem(
                            content = { Text(stringResource(R.string.reading_keep_title)) },
                            supportingContent = { Text(readingKeepLabel(keep)) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable(role = Role.Button) { choosingKeep = true },
                        )
                    }
                }
            }
            if (current == null) {
                item("reading-example") { ReadingExample(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
                return@LazyColumn
            }
            if (period == null) {
                // YOUAUDIT01_UNREADABLE_COUNTS_SUGGEST_NOTHING_V1
                item("reading-unreadable") { ReadingNote(stringResource(R.string.reading_counts_could_not_be_read)) }
                // The way out stays: after a lost Keystore key only Clear makes the counts readable.
                item("reading-clear") { ReadingClearButton { confirmDelete = "clear" } }
                return@LazyColumn
            }
            item("reading-chart") {
                ReadingCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SegmentedChoiceRow(
                            options = views,
                            selected = askedView,
                            label = {
                                when (it) {
                                    ReadingView.WEEK -> pluralStringResource(R.plurals.reading_days, READING_WEEK_DAYS, READING_WEEK_DAYS)
                                    ReadingView.MONTH -> readingKeepLabel(ReadingKeep.DAYS_30)
                                    ReadingView.YEAR -> readingMonthsLabel()
                                }
                            },
                            onSelect = {
                                chosenView = it.name
                                askedYearsBack = 0
                                chosenDay = null
                                showAll = false
                            },
                        )
                        // READINGPAGE01_THE_CHART_STAYS_UNDER_THE_FINGER_V1: the period's text keeps
                        // its space while a day is shown, so the tapped bar does not move.
                        Box {
                            ReadingPeriodTotals(
                                current,
                                period,
                                view,
                                yearsBack,
                                if (selectedDay == null) Modifier else Modifier.alpha(0f).clearAndSetSemantics {},
                            )
                            if (selectedDay != null) {
                                ReadingDayTotals(
                                    readingDateLabel(selectedDay, if (view == ReadingView.YEAR) "MMMMy" else "EEEEdMMMM"),
                                    period.slots.firstOrNull { it.epochDay == selectedDay }?.seconds ?: 0L,
                                )
                            }
                        }
                        ReadingDaysChart(
                            period.slots,
                            selectedDay,
                            onSelect = { chosenDay = it },
                            months = view == ReadingView.YEAR,
                        )
                        if (selectedDay != null) {
                            ReadingSlotArrows(period, selectedDay, months = view == ReadingView.YEAR, onSelect = { chosenDay = it })
                        } else if (view == ReadingView.YEAR && (yearsBack > 0 || current.hasEarlierThan(0))) {
                            ReadingYearArrows(
                                earlier = current.hasEarlierThan(yearsBack),
                                later = yearsBack > 0,
                                onMove = { askedYearsBack = yearsBack + it },
                            )
                        }
                    }
                }
            }
            readingRowItems(
                rows = shownRows,
                total = rows.size,
                ofOneDay = selectedDay != null,
                showAll = showAll,
                onShowAll = { showAll = !showAll },
                state = state,
            )
            readingSuggestionItems(current, communities, state)
            item("reading-clear") { ReadingClearButton { confirmDelete = "clear" } }
        }
    }

    if (choosingKeep) {
        AlertDialog(
            onDismissRequest = { choosingKeep = false },
            title = { Text(stringResource(R.string.reading_keep_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ReadingKeepChoices(keep) { choice ->
                        choosingKeep = false
                        // USAGEKEEP01_KEEPING_LESS_ASKS_V1: only when something would be deleted now.
                        if (current != null && current.firstEpochDay < choice.firstDay(current.lastEpochDay)) {
                            shorterKeep = choice.name
                        } else {
                            store.onDisk { setKeep(choice) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingKeep = false }) { Text(stringResource(R.string.scr_cancel)) } },
        )
    }
    shorterKeep?.let(ReadingKeep::valueOf)?.let { choice ->
        AlertDialog(
            onDismissRequest = { shorterKeep = null },
            title = { Text(stringResource(R.string.reading_keep_less_title)) },
            text = { Text(stringResource(R.string.reading_keep_less_text, readingKeepLabel(choice))) },
            confirmButton = {
                TextButton(
                    onClick = {
                        shorterKeep = null
                        chosenDay = null
                        askedYearsBack = 0
                        store.onDisk { setKeep(choice) }
                    },
                ) { Text(stringResource(R.string.all_delete)) }
            },
            dismissButton = { TextButton(onClick = { shorterKeep = null }) { Text(stringResource(R.string.scr_cancel)) } },
        )
    }
    confirmDelete?.let { action ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text(if (action == "off") stringResource(R.string.scr_turn_off_your_reading) else stringResource(R.string.scr_clear_your_reading)) },
            text = {
                Text(
                    if (action == "off") {
                        stringResource(R.string.all_what_was_counted_is_deleted_and_nothing)
                    } else {
                        stringResource(R.string.all_what_was_counted_is_deleted_counting_starts)
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = null
                        chosenDay = null
                        askedYearsBack = 0
                        // YOUAUDIT01_CLEAR_AND_TURN_ON_START_FROM_NOTHING_V1
                        resetReadingStatsRecorder(store)
                        if (action == "off") store.onDisk { setEnabled(false) } else store.onDisk { clear() }
                    },
                ) { Text(if (action == "off") stringResource(R.string.scr_turn_off) else stringResource(R.string.all_clear)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.scr_cancel)) } },
        )
    }
}

@Composable
private fun ReadingPeriodTotals(
    summary: ReadingSummary,
    period: ReadingPeriod,
    view: ReadingView,
    yearsBack: Int,
    modifier: Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            when {
                yearsBack > 0 && view == ReadingView.YEAR -> stringResource(
                    R.string.reading_from_to,
                    readingDateLabel(period.slots.first().epochDay, "MMMy"),
                    readingDateLabel(period.slots.last().epochDay, "MMMy"),
                )
                period.slots.any { it.seconds == null } -> stringResource(
                    R.string.all_since,
                    readingDateLabel(summary.firstEpochDay, if (view == ReadingView.YEAR) "dMMMMy" else "dMMMM"),
                )
                view == ReadingView.YEAR ->
                    pluralStringResource(R.plurals.reading_last_months, READING_YEAR_MONTHS, READING_YEAR_MONTHS)
                else -> pluralStringResource(R.plurals.reading_last_days, period.slots.size, period.slots.size)
            },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(readingDayTimeLabel(period.totalSeconds), style = MaterialTheme.typography.headlineMedium)
        if (period.totalSeconds > 0L) {
            ReadingDetail(stringResource(R.string.reading_average_a_day, readingDurationLabel(period.averageSecondsPerDay).asString()))
        }
        if (view == ReadingView.WEEK) {
            summary.weekChangePercent()?.let { percent ->
                ReadingDetail(
                    when {
                        percent > 0 -> stringResource(R.string.reading_more_than_week_before, percent)
                        percent < 0 -> stringResource(R.string.reading_less_than_week_before, abs(percent))
                        else -> stringResource(R.string.reading_same_as_week_before)
                    },
                )
            }
        }
    }
}

@Composable
private fun ReadingDayTotals(title: String, seconds: Long) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(readingDayTimeLabel(seconds), style = MaterialTheme.typography.headlineMedium)
    }
}

/** READINGPAGE01_A_DAY_HAS_ARROWS_V1: a month's bars are narrow; the arrows reach every day (or month). */
@Composable
private fun ReadingSlotArrows(period: ReadingPeriod, day: Long, months: Boolean, onSelect: (Long?) -> Unit) {
    val counted = period.slots.filter { it.seconds != null }.map { it.epochDay }
    val index = counted.indexOf(day)
    ReadingArrows(
        previous = stringResource(if (months) R.string.reading_previous_month else R.string.reading_previous_day),
        next = stringResource(if (months) R.string.reading_next_month else R.string.reading_next_day),
        onPrevious = counted.getOrNull(index - 1)?.let { { onSelect(it) } },
        onNext = counted.getOrNull(index + 1)?.let { { onSelect(it) } },
    ) {
        TextButton(onClick = { onSelect(null) }) {
            Text(stringResource(if (months) R.string.reading_all_months else R.string.reading_all_days))
        }
    }
}

/** USAGEKEEP01_EARLIER_YEARS_ARE_ONE_ARROW_AWAY_V1: only when counts go further back than the chart. */
@Composable
private fun ReadingYearArrows(earlier: Boolean, later: Boolean, onMove: (Int) -> Unit) = ReadingArrows(
    previous = stringResource(R.string.reading_earlier_months),
    next = stringResource(R.string.reading_later_months),
    onPrevious = if (earlier) ({ onMove(1) }) else null,
    onNext = if (later) ({ onMove(-1) }) else null,
) {}

@Composable
private fun ReadingArrows(
    previous: String,
    next: String,
    onPrevious: (() -> Unit)?,
    onNext: (() -> Unit)?,
    middle: @Composable () -> Unit,
) = Row(
    Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
) {
    IconButton(onClick = { onPrevious?.invoke() }, enabled = onPrevious != null) {
        Icon(Symbols.ChevronRight, previous, Modifier.rotate(180f))
    }
    middle()
    IconButton(onClick = { onNext?.invoke() }, enabled = onNext != null) { Icon(Symbols.ChevronRight, next) }
}

private fun LazyListScope.readingRowItems(
    rows: List<ReadingRow>,
    total: Int,
    ofOneDay: Boolean,
    showAll: Boolean,
    onShowAll: () -> Unit,
    state: SubshellState,
) {
    item("reading-rows-title") { ReadingHeading(stringResource(R.string.scr_communities_you_read)) }
    if (rows.isEmpty()) {
        item("reading-rows-empty") {
            ReadingNote(
                stringResource(
                    if (ofOneDay) R.string.reading_nothing_counted else R.string.all_nothing_counted_yet_communities_and_posts_you,
                ),
            )
        }
        return
    }
    val most = rows.first().seconds.coerceAtLeast(1L)
    items(rows, key = { "reading-row-${it.kind}-${it.name}" }) { row -> ReadingRowItem(row, row.seconds.toFloat() / most, state) }
    if (total > READING_STATS_COMMUNITY_ROWS) {
        item("reading-rows-all") {
            TextButton(onClick = onShowAll, modifier = Modifier.padding(horizontal = 8.dp)) {
                Text(stringResource(if (showAll) R.string.all_show_less else R.string.all_show_all))
            }
        }
    }
}

@Composable
private fun ReadingRowItem(row: ReadingRow, share: Float, state: SubshellState) {
    val name = row.name
    // The counts keep names in lower case; the subscriptions know how Reddit writes them.
    val subscribed = LocalReadingStatsCommunities.current.subscribedNames
    val shownName = remember(name, subscribed) { subscribed?.firstOrNull { it.equals(name, ignoreCase = true) } ?: name }
    ReadingRowLayout(
        icon = {
            when (row.kind) {
                ReadingRowKind.HOME -> ReadingSymbol(Symbols.Home)
                ReadingRowKind.HIDDEN -> ReadingSymbol(Symbols.VisibilityOff)
                ReadingRowKind.COMMUNITY -> ReadingCommunityIcon(shownName.orEmpty(), state)
            }
        },
        name = when (row.kind) {
            ReadingRowKind.HOME -> stringResource(R.string.reading_home_row)
            ReadingRowKind.HIDDEN -> stringResource(R.string.reading_hidden_row)
            ReadingRowKind.COMMUNITY -> stringResource(R.string.scr_r, shownName.orEmpty())
        },
        seconds = row.seconds,
        counts = readingCountsLabel(row.opens, row.postOpens).asString(),
        share = share,
        modifier = if (name != null) Modifier.clickable { state.openSubreddit(shownName ?: name) } else Modifier,
    )
}

/**
 * One row under a chart. READINGPAGE01_SHARE_BARS_ARE_EQUALLY_WIDE_V1: the time shares the name's line,
 * not the row's trailing slot, which took a different width from each bar.
 */
@Composable
internal fun ReadingRowLayout(
    icon: @Composable () -> Unit,
    name: String,
    seconds: Long,
    counts: String,
    share: Float,
    modifier: Modifier = Modifier,
) = ListItem(
    leadingContent = icon,
    content = {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(
                readingDurationLabel(seconds).asString(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    },
    modifier = modifier,
    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    supportingContent = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (counts.isNotBlank()) Text(counts)
            ReadingShareBar(share, Modifier.padding(top = 2.dp))
        }
    },
)

/** READINGPAGE01_SUGGESTIONS_ARE_LAZY_ROWS_V1: there can be a hundred, so each is its own item. */
private fun LazyListScope.readingSuggestionItems(
    summary: ReadingSummary,
    communities: ReadingStatsCommunities,
    state: SubshellState,
) {
    val subscribed = communities.subscribedNames ?: return
    item("reading-suggestions-title") { ReadingHeading(stringResource(R.string.scr_subscriptions_you_never_open)) }
    val suggestions = readingSuggestions(summary, subscribed, state::isCommunityHidden)
    item("reading-suggestions-note") {
        ReadingNote(
            if (!summary.suggestionsReady) {
                stringResource(
                    R.string.all_shown_after_days_of_counting_to_go,
                    READING_STATS_SUGGESTION_MIN_DAYS,
                    READING_STATS_SUGGESTION_MIN_DAYS - summary.days,
                )
            } else {
                pluralStringResource(
                    if (suggestions.isEmpty()) R.plurals.reading_opened_every_community else R.plurals.reading_not_opened_in,
                    summary.suggestionDays,
                    summary.suggestionDays,
                )
            },
        )
    }
    items(suggestions, key = { "reading-suggestion-$it" }) { name -> ReadingSuggestionItem(name, communities, state) }
}

@Composable
private fun ReadingSuggestionItem(name: String, communities: ReadingStatsCommunities, state: SubshellState) {
    val leaving = communities.leavingName.equals(name, ignoreCase = true)
    ListItem(
        leadingContent = { ReadingCommunityIcon(name, state) },
        content = { Text(stringResource(R.string.scr_r, name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        supportingContent = if (communities.leaveFailedName.equals(name, ignoreCase = true)) {
            { Text(stringResource(R.string.scr_couldn_t_leave_try_again_from_the), color = MaterialTheme.colorScheme.error) }
        } else {
            null
        },
        trailingContent = {
            Row {
                TextButton(onClick = { state.toggleHiddenCommunity(name) }, enabled = !leaving) { Text(stringResource(R.string.scr_hide)) }
                TextButton(onClick = { communities.onLeave(name) }, enabled = !leaving) {
                    Text(if (leaving) stringResource(R.string.all_leaving) else stringResource(R.string.all_leave))
                }
            }
        },
    )
}

/** The name stands beside it, so the icon is not read aloud. Asked for once, when the row is shown. */
@Composable
private fun ReadingCommunityIcon(name: String, state: SubshellState) {
    val identity = state.communityFor(name)
    LaunchedEffect(name) { if (identity?.iconImageUri == null) state.ensureCommunityIdentity(name) }
    CommunityAvatar(
        name = name,
        accent = identity?.let { Color(it.accent) } ?: accentFor(name),
        iconImageUri = identity?.iconImageUri,
        modifier = Modifier.size(40.dp).clearAndSetSemantics {},
    )
}

@Composable
internal fun ReadingSymbol(symbol: ImageVector) = Box(
    Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
    contentAlignment = Alignment.Center,
) { Icon(symbol, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer) }

@Composable
private fun ReadingCard(content: @Composable () -> Unit) = Surface(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainerLow,
) { Column { content() } }

@Composable
private fun ReadingHeading(text: String) = Text(
    text,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
)

@Composable
private fun ReadingNote(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
)

@Composable
private fun ReadingDetail(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun ReadingClearButton(onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.scr_clear))
    }
}
