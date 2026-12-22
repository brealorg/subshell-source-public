package io.github.brealorg.subshell.ui.screens

import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.diagnostics.DetailedDiagnostics
import io.github.brealorg.subshell.data.diagnostics.DetailedLogState
import io.github.brealorg.subshell.data.diagnostics.DetailedLogSummary
import io.github.brealorg.subshell.data.diagnostics.MediaOutcomeCounts
import io.github.brealorg.subshell.data.diagnostics.detailedLogSummary
import io.github.brealorg.subshell.data.diagnostics.renderDetailedLog
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.auth.RedditCompatibilityConfigurationController
import io.github.brealorg.subshell.data.account.RedditAccessCheckResult
import io.github.brealorg.subshell.data.account.RedditAccessProbe
import io.github.brealorg.subshell.data.account.RedditAccessProbeOutcome
import io.github.brealorg.subshell.data.diagnostics.RedditAccessCheckRecord
import io.github.brealorg.subshell.data.privateprefs.PrivateDataStatus
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.data.diagnostics.RedditAccessCheckStore
import io.github.brealorg.subshell.data.error.REDDIT_BLOCK_PAGE_REASON
import io.github.brealorg.subshell.data.diagnostics.DiagnosticEvent
import io.github.brealorg.subshell.data.diagnostics.DiagnosticEventStore
import io.github.brealorg.subshell.data.diagnostics.DiagnosticEvents
import io.github.brealorg.subshell.data.diagnostics.DiagnosticLevel
import io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation
import io.github.brealorg.subshell.data.diagnostics.DiagnosticSnapshot
import io.github.brealorg.subshell.data.diagnostics.DiagnosticSubsystem
import io.github.brealorg.subshell.data.diagnostics.PrefilledDiagnosticIssueOutcome
import io.github.brealorg.subshell.data.diagnostics.StagedDiagnosticReport
import io.github.brealorg.subshell.data.diagnostics.SubshellDiagnosticSupport
import io.github.brealorg.subshell.data.diagnostics.CrashRecordStore
import io.github.brealorg.subshell.data.diagnostics.buildDiagnosticReport
import io.github.brealorg.subshell.data.diagnostics.copyDiagnosticReport
import io.github.brealorg.subshell.data.diagnostics.diagnosticReportEnvironment
import io.github.brealorg.subshell.data.diagnostics.openPrefilledDiagnosticGitHubIssue
import io.github.brealorg.subshell.data.diagnostics.shareDiagnosticReport
import io.github.brealorg.subshell.data.diagnostics.shareDiagnosticReportByEmail
import io.github.brealorg.subshell.data.diagnostics.stageDiagnosticReport
import io.github.brealorg.subshell.ui.components.RouteTopBar
import io.github.brealorg.subshell.ui.components.rememberRouteTopBarScrollBehavior
import io.github.brealorg.subshell.ui.symbols.Symbols
import io.github.brealorg.subshell.ui.theme.groupedRowShape
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.brealorg.subshell.ui.components.InlineProgressIndicator

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DiagnosticsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    // REDDITCHECK01_CHECK_REDDIT_ACCESS_V1: null (signed out, tests) hides Check Reddit access.
    checkRedditAccess: (suspend () -> RedditAccessCheckResult)? = null,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val store = remember(appContext) { DiagnosticEventStore(appContext) }
    val crashStore = remember(appContext) { CrashRecordStore(appContext) }
    val accessCheckStore = remember(appContext) { RedditAccessCheckStore(appContext) }
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val reportSheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val subsystemSheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))
    val supportConfiguration = SubshellDiagnosticSupport.configuration

    var snapshot by remember { mutableStateOf(DiagnosticSnapshot()) }
    var levelFilterName by rememberSaveable { mutableStateOf(ALL_FILTER) }
    var subsystemFilterName by rememberSaveable { mutableStateOf(ALL_FILTER) }
    var reportBusy by remember { mutableStateOf(false) }
    var stagedReport by remember { mutableStateOf<StagedDiagnosticReport?>(null) }
    var clearConfirmationVisible by rememberSaveable { mutableStateOf(false) }
    var overflowVisible by rememberSaveable { mutableStateOf(false) }
    var subsystemSheetVisible by rememberSaveable { mutableStateOf(false) }
    var privacyExpanded by rememberSaveable { mutableStateOf(false) }
    var accessCheck by remember { mutableStateOf<RedditAccessCheckRecord?>(null) }
    var accessCheckBusy by remember { mutableStateOf(false) }
    var privateData by remember { mutableStateOf<PrivateDataStatus?>(null) }
    // DIAGDETAIL02_A_DETAILED_LOG_IS_A_CHOICE_V1
    var detailedState by remember { mutableStateOf(DetailedLogState()) }
    var detailedEntries by remember { mutableIntStateOf(0) }
    var detailedDialogName by rememberSaveable { mutableStateOf(DetailedLoggingDialog.NONE.name) }
    var detailedShare by remember { mutableStateOf<Pair<DetailedLogSummary, String>?>(null) }
    suspend fun reloadDetailed() {
        val (state, entries) = withContext(Dispatchers.IO) {
            val state = DetailedDiagnostics.refresh()
            state to (DetailedDiagnostics.log()?.status()?.entries ?: 0)
        }
        detailedState = state
        detailedEntries = entries
    }
    LaunchedEffect(appContext) { reloadDetailed() }
    LaunchedEffect(appContext) {
        privateData = withContext(Dispatchers.IO) {
            runCatching { SealedKeysPreferences.statusOf(appContext) }.getOrNull()
        }
    }

    fun showMessage(message: String) {
        coroutineScope.launch {
            snackbarHostState.showSnackbar(message)
        }
    }

    fun createDiagnosticReport(markUserIncident: Boolean) {
        reportBusy = true
        coroutineScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    if (markUserIncident) {
                        store.recordUserIncident()
                    }
                    val updated = store.record(DiagnosticEvents.reportCreated())
                    val reportText = buildDiagnosticReport(
                        snapshot = updated,
                        environment = diagnosticReportEnvironment(appContext).copy(
                            redditApiValues = RedditCompatibilityConfigurationController(appContext)
                                .apiValuesDiagnosticToken(),
                        ),
                        crashes = crashStore.records(),
                        // ISSUE272_NOTIFICATION_STATE_IN_THE_REPORT_V1
                        notifications = runCatching {
                            io.github.brealorg.subshell.inbox.readNotificationDiagnostics(appContext)
                        }.getOrNull(),
                        inboxStatus = io.github.brealorg.subshell.data.diagnostics
                            .InboxDiagnosticStatusStore(appContext).read(),
                        // ISSUE32_REDDIT_REFUSALS_IN_THE_REPORT_V1
                        oauthClientMode = RedditCompatibilityConfigurationController(appContext)
                            .oauthClientModeDiagnosticToken(),
                        redditRefusals = io.github.brealorg.subshell.data.diagnostics
                            .RedditRefusalStore(appContext).read(),
                        // ISSUE281_THREAD_READS_IN_THE_REPORT_V1
                        redditReads = io.github.brealorg.subshell.data.diagnostics
                            .RedditReadEventStore(appContext).read(),
                        rateLimit = io.github.brealorg.subshell.data.diagnostics
                            .RedditReadDiagnostics.rateLimitSnapshot(),
                        // REDDITCHECK01_CHECK_REDDIT_ACCESS_V1
                        redditAccessCheck = accessCheckStore.read(),
                        // DIAGDETAIL01_MEDIA_COUNTS_GIVE_THE_FAILURE_RATE_V1
                        mediaCounts = MediaOutcomeCounts.read(),
                        // DIAGDETAIL01_THE_REPORT_SAYS_A_DETAILED_LOG_EXISTS_V1
                        detailedLog = DetailedDiagnostics.log()?.status(),
                    )
                    val staged = stageDiagnosticReport(appContext, reportText)
                    updated to staged
                }
            }
            // LOWUI6_CANCELLATION_IS_RETHROWN_V1 (OCB-212): leaving the screen is
            // not a failed report.
            result.exceptionOrNull()?.let { error -> if (error is CancellationException) throw error }
            reportBusy = false
            result.onSuccess { (updated, staged) ->
                snapshot = updated
                stagedReport = staged
            }.onFailure {
                showMessage(
                    if (markUserIncident) {
                        context.getString(R.string.diag_ui_report_failed_problem)
                    } else {
                        context.getString(R.string.diag_ui_report_failed)
                    },
                )
            }
        }
    }

    // REDDITCHECK01_CHECK_REDDIT_ACCESS_V1: one read of each kind, then the
    // answers are kept for the report and shown under the button.
    fun runRedditAccessCheck(check: suspend () -> RedditAccessCheckResult) {
        accessCheckBusy = true
        coroutineScope.launch {
            // REFINE05_A_FAILED_ACCESS_CHECK_DOES_NOT_ASK_TO_SIGN_IN_V1: a dropped connection is
            // not a missing sign-in; only NotChecked (no session) asks the reader to sign in.
            var failed = false
            val result = try {
                check()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
                RedditAccessCheckResult.NotChecked
            } finally {
                accessCheckBusy = false
            }
            if (result is RedditAccessCheckResult.Checked) {
                val now = System.currentTimeMillis()
                withContext(Dispatchers.IO) { accessCheckStore.write(result.probes, now) }
                accessCheck = RedditAccessCheckRecord(now, result.probes)
            } else {
                showMessage(context.getString(R.string.diag_ui_access_failed).takeIf { failed } ?: context.getString(R.string.diag_ui_access_sign_in))
            }
        }
    }

    // LOWUI8_DIAGNOSTICS_OPENED_ONCE_PER_VISIT_V1 (OCB-213): a recreation
    // composes the screen again; the visit is recorded once and later
    // compositions only read the events.
    var openedRecorded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(store) {
        snapshot = withContext(Dispatchers.IO) {
            if (openedRecorded) {
                store.snapshot()
            } else {
                store.record(DiagnosticEvents.diagnosticsOpened())
            }
        }
        openedRecorded = true
        accessCheck = withContext(Dispatchers.IO) { accessCheckStore.read() }
    }

    if (clearConfirmationVisible) {
        AlertDialog(
            onDismissRequest = { clearConfirmationVisible = false },
            title = { Text(stringResource(R.string.diag_ui_clear_title)) },
            text = {
                Text(stringResource(R.string.diag_ui_clear_text))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clearConfirmationVisible = false
                        coroutineScope.launch {
                            snapshot = withContext(Dispatchers.IO) {
                                store.clear()
                                crashStore.clear()
                                io.github.brealorg.subshell.data.diagnostics.InboxDiagnosticStatusStore(appContext).clear()
                                io.github.brealorg.subshell.data.diagnostics.RedditRefusalStore(appContext).clear()
                                io.github.brealorg.subshell.data.diagnostics.RedditReadEventStore(appContext).clear()
                                accessCheckStore.clear()
                                // DIAGDETAIL02_THE_LOG_IS_SEALED_AND_LOCAL_V1: Clear takes the detailed
                                // entries and the media counts too (the on/off choice stays).
                                DetailedDiagnostics.log()?.clearEntries()
                                MediaOutcomeCounts.clear()
                                io.github.brealorg.subshell.data.diagnostics.clearStagedDiagnosticReports(appContext)
                                store.snapshot()
                            }
                            accessCheck = null
                            reloadDetailed()
                            showMessage(context.getString(R.string.diag_ui_cleared))
                        }
                    },
                ) {
                    Text(stringResource(R.string.all_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { clearConfirmationVisible = false }) {
                    Text(stringResource(R.string.all_cancel))
                }
            },
        )
    }

    // DIAGDETAIL02_EVERY_WAY_IN_PASSES_A_WARNING_V1
    when (DetailedLoggingDialog.valueOf(detailedDialogName)) {
        DetailedLoggingDialog.DAY, DetailedLoggingDialog.ALWAYS -> {
            val always = detailedDialogName == DetailedLoggingDialog.ALWAYS.name
            DetailedLoggingEnableDialog(
                always = always,
                onConfirm = {
                    detailedDialogName = DetailedLoggingDialog.NONE.name
                    coroutineScope.launch {
                        withContext(Dispatchers.IO) {
                            DetailedDiagnostics.log()?.let { log ->
                                if (always) {
                                    log.keepOn()
                                    io.github.brealorg.subshell.data.diagnostics.DetailedLogExpiry.cancel(appContext)
                                } else {
                                    log.turnOnForADay().untilEpochMs?.let { until ->
                                        io.github.brealorg.subshell.data.diagnostics.DetailedLogExpiry.schedule(appContext, until)
                                    }
                                }
                            }
                        }
                        reloadDetailed()
                    }
                },
                onDismiss = { detailedDialogName = DetailedLoggingDialog.NONE.name },
            )
        }
        // A recreation keeps the dialog's name but not the text it showed: it closes, and Share is
        // pressed again.
        DetailedLoggingDialog.SHARE -> detailedShare?.let { (summary, text) ->
            val shareFailed = stringResource(R.string.diag_detailed_share_failed)
            DetailedLogShareDialog(
                summary = summary,
                text = text,
                onShare = {
                    detailedDialogName = DetailedLoggingDialog.NONE.name
                    coroutineScope.launch {
                        val staged = withContext(Dispatchers.IO) {
                            runCatching {
                                stageDiagnosticReport(appContext, text, namePrefix = io.github.brealorg.subshell.data.diagnostics.DetailedDiagnosticLog.STAGED_NAME_PREFIX)
                            }.getOrNull()
                        }
                        val shared = staged != null &&
                            shareDiagnosticReport(context, staged, subject = "subshell detailed diagnostic log")
                        if (!shared) showMessage(shareFailed)
                    }
                },
                onDismiss = { detailedDialogName = DetailedLoggingDialog.NONE.name },
            )
        } ?: LaunchedEffect(Unit) { detailedDialogName = DetailedLoggingDialog.NONE.name }
        DetailedLoggingDialog.NONE -> Unit
    }

    if (subsystemSheetVisible) {
        ModalBottomSheet(
            onDismissRequest = { subsystemSheetVisible = false },
            sheetState = subsystemSheetState,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
                    .selectableGroup(),
            ) {
                Text(
                    text = stringResource(R.string.diag_ui_filter_subsystem),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
                SubsystemSheetRow(
                    selected = subsystemFilterName == ALL_FILTER,
                    label = stringResource(R.string.diag_ui_all_subsystems),
                    onClick = {
                        subsystemFilterName = ALL_FILTER
                        subsystemSheetVisible = false
                    },
                )
                DiagnosticSubsystem.entries.forEach { subsystem ->
                    SubsystemSheetRow(
                        selected = subsystemFilterName == subsystem.name,
                        label = diagnosticSubsystemLabel(subsystem),
                        onClick = {
                            subsystemFilterName = subsystem.name
                            subsystemSheetVisible = false
                        },
                    )
                }
            }
        }
    }

    stagedReport?.let { report ->
        ModalBottomSheet(
            onDismissRequest = { stagedReport = null },
            sheetState = reportSheetState,
        sheetGesturesEnabled = false,
        dragHandle = null,
        ) {
            val environment = diagnosticReportEnvironment(appContext)
            DiagnosticReportPreviewSheet(
                report = report,
                canonicalDestinationsConfigured = supportConfiguration.hasCanonicalDestinations,
                onClose = { stagedReport = null },
                onGitHubIssue = supportConfiguration.githubRepository?.let { repository ->
                    {
                        val outcome = openPrefilledDiagnosticGitHubIssue(
                            context = context,
                            repository = repository,
                            environment = environment,
                            report = report,
                        )
                        showMessage(
                            when (outcome) {
                                PrefilledDiagnosticIssueOutcome.OPENED_REPORT_COPIED ->
                                    context.getString(R.string.diag_ui_github_copied)
                                PrefilledDiagnosticIssueOutcome.OPENED_REPORT_NOT_COPIED ->
                                    context.getString(R.string.diag_ui_github_not_copied)
                                PrefilledDiagnosticIssueOutcome.NOT_OPENED ->
                                    context.getString(R.string.diag_ui_no_browser)
                            },
                        )
                    }
                },
                onEmail = supportConfiguration.emailAddress?.let { emailAddress ->
                    {
                        val shared = shareDiagnosticReportByEmail(
                            context = context,
                            report = report,
                            emailAddress = emailAddress,
                            environment = environment,
                        )
                        showMessage(
                            if (shared) {
                                context.getString(R.string.diag_ui_email_ready)
                            } else {
                                context.getString(R.string.diag_ui_no_email)
                            },
                        )
                    }
                },
                onCopy = {
                    val copied = copyDiagnosticReport(context, report)
                    showMessage(
                        if (copied) {
                            context.getString(R.string.diag_ui_copied)
                        } else {
                            context.getString(R.string.diag_ui_clipboard_unavailable)
                        },
                    )
                },
                onShare = {
                    val shared = shareDiagnosticReport(context, report)
                    showMessage(
                        if (shared) {
                            context.getString(R.string.diag_ui_share_ready)
                        } else {
                            context.getString(R.string.diag_ui_no_share)
                        },
                    )
                },
            )
        }
    }

    val levelFilter = levelFilterName
        .takeUnless { it == ALL_FILTER }
        ?.let { runCatching { DiagnosticLevel.valueOf(it) }.getOrNull() }
    val subsystemFilter = subsystemFilterName
        .takeUnless { it == ALL_FILTER }
        ?.let { runCatching { DiagnosticSubsystem.valueOf(it) }.getOrNull() }
    val visibleEvents = remember(snapshot, levelFilter, subsystemFilter) {
        snapshot.events.asReversed().filter { event ->
            (levelFilter == null || event.level == levelFilter) &&
                (subsystemFilter == null || event.subsystem == subsystemFilter)
        }
    }

    Box(modifier.fillMaxSize()) {
        val routeTopBarScroll = rememberRouteTopBarScrollBehavior()
        Column(Modifier.fillMaxSize().nestedScroll(routeTopBarScroll.nestedScrollConnection)) {
            RouteTopBar(
                title = { Text(stringResource(R.string.diag_ui_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Symbols.ArrowBack, contentDescription = stringResource(R.string.all_back))
                    }
                },
                actions = {
                    Box {
                        IconButton(
                            onClick = { overflowVisible = true },
                            enabled = snapshot.events.isNotEmpty(),
                        ) {
                            Icon(Symbols.MoreVert, contentDescription = stringResource(R.string.diag_ui_more_options))
                        }
                        DropdownMenu(
                            expanded = overflowVisible,
                            onDismissRequest = { overflowVisible = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.diag_ui_clear_menu)) },
                                onClick = {
                                    overflowVisible = false
                                    clearConfirmationVisible = true
                                },
                                enabled = snapshot.events.isNotEmpty(),
                            )
                        }
                    }
                },
                scrollBehavior = routeTopBarScroll,
            )

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            ) {
                item("diagnostics-status") {
                    DiagnosticsStatusCard(
                        snapshot = snapshot,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }

                item("diagnostics-report-action") {
                    Button(
                        onClick = {
                            createDiagnosticReport(markUserIncident = false)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .padding(bottom = 10.dp),
                        enabled = !reportBusy,
                        shape = MaterialTheme.shapes.extraLarge,
                    ) {
                        if (reportBusy) {
                            InlineProgressIndicator(color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(Modifier.width(8.dp))
                        } else {
                            Icon(
                                Symbols.History,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(if (reportBusy) stringResource(R.string.diag_ui_creating) else stringResource(R.string.diag_ui_create))
                    }
                }

                item("diagnostics-user-incident") {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.diag_ui_incident_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = stringResource(R.string.diag_ui_incident_text),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(
                                onClick = {
                                    createDiagnosticReport(markUserIncident = true)
                                },
                                enabled = !reportBusy,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    Symbols.Error,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.diag_ui_report_problem))
                            }
                        }
                    }
                }

                checkRedditAccess?.let { check ->
                    item("diagnostics-reddit-access") {
                        RedditAccessCheckCard(
                            record = accessCheck,
                            busy = accessCheckBusy,
                            onCheck = { runRedditAccessCheck(check) },
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                    }
                }

                item("diagnostics-detailed-logging") {
                    val turnedOff = stringResource(R.string.diag_detailed_turned_off)
                    DetailedLoggingCard(
                        state = detailedState,
                        entries = detailedEntries,
                        onTurnOnForADay = { detailedDialogName = DetailedLoggingDialog.DAY.name },
                        onKeepOn = { detailedDialogName = DetailedLoggingDialog.ALWAYS.name },
                        onTurnOff = {
                            coroutineScope.launch {
                                withContext(Dispatchers.IO) {
                                    DetailedDiagnostics.log()?.turnOff()
                                    io.github.brealorg.subshell.data.diagnostics.DetailedLogExpiry.cancel(appContext)
                                }
                                reloadDetailed()
                                showMessage(turnedOff)
                            }
                        },
                        onShare = {
                            coroutineScope.launch {
                                detailedShare = withContext(Dispatchers.IO) {
                                    val entries = DetailedDiagnostics.log()?.entries().orEmpty()
                                    detailedLogSummary(entries) to renderDetailedLog(
                                        entries,
                                        diagnosticReportEnvironment(appContext),
                                    )
                                }
                                detailedDialogName = DetailedLoggingDialog.SHARE.name
                            }
                        },
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }

                item("diagnostics-privacy") {
                    PrivacyBoundaryCard(
                        expanded = privacyExpanded,
                        onToggle = { privacyExpanded = !privacyExpanded },
                        privateData = privateData,
                        modifier = Modifier.padding(bottom = 16.dp),
                    )
                }

                item("diagnostics-filters") {
                    Column(
                        modifier = Modifier.padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.diag_ui_severity),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        // LOWUI7_PREVIEWS_GROW_WITH_LARGE_TEXT_V1 (OCB-316): the chips
                        // scroll sideways instead of being cut off at large text.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            DiagnosticFilterChip(
                                selected = levelFilterName == ALL_FILTER,
                                label = stringResource(R.string.diag_ui_all_levels),
                                onClick = { levelFilterName = ALL_FILTER },
                            )
                            DiagnosticLevel.entries.forEach { level ->
                                DiagnosticFilterChip(
                                    selected = levelFilterName == level.name,
                                    label = diagnosticLevelLabel(level),
                                    onClick = { levelFilterName = level.name },
                                )
                            }
                        }

                        SubsystemFilterSurface(
                            selectedLabel = subsystemFilter?.let(::diagnosticSubsystemLabel)
                                ?: stringResource(R.string.diag_ui_all_subsystems),
                            onClick = { subsystemSheetVisible = true },
                        )
                    }
                }

                item("diagnostics-event-header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.diag_ui_event_history),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Text(
                                if (levelFilter == null && subsystemFilter == null) {
                                    stringResource(R.string.diag_ui_newest_first)
                                } else {
                                    stringResource(R.string.diag_ui_filtered_history)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            if (levelFilter == null && subsystemFilter == null) {
                                "${snapshot.events.size} events"
                            } else {
                                "${visibleEvents.size} shown"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (visibleEvents.isEmpty()) {
                    item("diagnostics-empty") {
                        DiagnosticsEmptyState(
                            filtered = snapshot.events.isNotEmpty(),
                        )
                    }
                } else {
                    itemsIndexed(
                        items = visibleEvents,
                        key = { _, event -> event.id },
                    ) { index, event ->
                        DiagnosticEventRow(
                            event = event,
                            index = index,
                            total = visibleEvents.size,
                            modifier = Modifier.padding(
                                bottom = if (index == visibleEvents.lastIndex) 0.dp else 1.dp,
                            ),
                        )
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun DiagnosticsStatusCard(
    snapshot: DiagnosticSnapshot,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    modifier = Modifier.size(42.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Symbols.Storage,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.diag_ui_active),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Text(
                        stringResource(R.string.diag_ui_always_on),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DiagnosticMetric(
                    value = "${snapshot.events.size}",
                    label = stringResource(R.string.diag_ui_metric_events),
                    modifier = Modifier.weight(1f),
                )
                DiagnosticMetric(
                    value = formatDiagnosticBytes(snapshot.bytesUsed),
                    label = stringResource(R.string.diag_ui_metric_stored),
                    modifier = Modifier.weight(1f),
                )
                DiagnosticMetric(
                    value = stringResource(R.string.diag_ui_metric_on),
                    label = stringResource(R.string.diag_ui_metric_auto_prune),
                    modifier = Modifier.weight(1f),
                )
            }

            if (snapshot.invalidRecordCount > 0 || snapshot.droppedEventCount > 0L) {
                val prunedText = stringResource(R.string.diag_ui_pruned, snapshot.droppedEventCount)
                val invalidText = stringResource(R.string.diag_ui_invalid, snapshot.invalidRecordCount)
                Text(
                    buildString {
                        if (snapshot.droppedEventCount > 0L) {
                            append(prunedText)
                        }
                        if (snapshot.droppedEventCount > 0L && snapshot.invalidRecordCount > 0) {
                            append(" · ")
                        }
                        if (snapshot.invalidRecordCount > 0) {
                            append(invalidText)
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticMetric(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// REDDITCHECK01_CHECK_REDDIT_ACCESS_V1
@Composable
private fun RedditAccessCheckCard(
    record: RedditAccessCheckRecord?,
    busy: Boolean,
    onCheck: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.diag_ui_access_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.diag_ui_access_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            record?.let { checked ->
                val asked = checked.probes.filter { it.outcome != RedditAccessProbeOutcome.SKIPPED }
                val working = asked.count { it.outcome == RedditAccessProbeOutcome.ANSWERED }
                Text(
                    text = stringResource(R.string.diag_ui_access_checked, diagnosticEventTime(checked.checkedAtEpochMs), working, asked.size),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                checked.probes.forEach { probe ->
                    val failed = probe.outcome != RedditAccessProbeOutcome.ANSWERED &&
                        probe.outcome != RedditAccessProbeOutcome.SKIPPED
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = redditAccessEndpointLabel(probe.endpoint),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = redditAccessProbeStatus(probe),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (failed) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
            TextButton(
                onClick = onCheck,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (busy) {
                    InlineProgressIndicator()
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.diag_ui_checking))
                } else {
                    Text(if (record == null) stringResource(R.string.diag_ui_check) else stringResource(R.string.diag_ui_check_again))
                }
            }
        }
    }
}

@Composable
internal fun redditAccessEndpointLabel(endpoint: String): String = when (endpoint) {
    "me" -> stringResource(R.string.diag_ui_ep_me)
    "prefs" -> stringResource(R.string.diag_ui_ep_prefs)
    "subscriptions" -> stringResource(R.string.diag_ui_ep_subscriptions)
    "best" -> stringResource(R.string.diag_ui_ep_best)
    "popular" -> stringResource(R.string.diag_ui_ep_popular)
    "community_about" -> stringResource(R.string.diag_ui_ep_community_about)
    "thread" -> stringResource(R.string.diag_ui_ep_thread)
    "api_info" -> stringResource(R.string.diag_ui_ep_api_info)
    "by_id" -> stringResource(R.string.diag_ui_ep_by_id)
    "morechildren" -> stringResource(R.string.diag_ui_ep_morechildren)
    "duplicates" -> stringResource(R.string.diag_ui_ep_duplicates)
    "user_about" -> stringResource(R.string.diag_ui_ep_user_about)
    "user_comments" -> stringResource(R.string.diag_ui_ep_user_comments)
    "inbox" -> stringResource(R.string.diag_ui_ep_inbox)
    "search_posts" -> stringResource(R.string.diag_ui_ep_search_posts)
    "search_communities" -> stringResource(R.string.diag_ui_ep_search_communities)
    "multis" -> stringResource(R.string.diag_ui_ep_multis)
    else -> endpoint
}

@Composable
internal fun redditAccessProbeStatus(probe: RedditAccessProbe): String = when (probe.outcome) {
    RedditAccessProbeOutcome.ANSWERED -> stringResource(R.string.diag_ui_st_works)
    RedditAccessProbeOutcome.SKIPPED -> stringResource(R.string.diag_ui_st_not_checked)
    RedditAccessProbeOutcome.PROTOCOL_FAILURE -> stringResource(R.string.diag_ui_st_unreadable)
    RedditAccessProbeOutcome.TRANSPORT_FAILURE -> stringResource(R.string.diag_ui_st_no_connection)
    RedditAccessProbeOutcome.HTTP_FAILURE -> when {
        probe.detail == REDDIT_BLOCK_PAGE_REASON -> stringResource(R.string.diag_ui_st_blocked, probe.statusCode ?: 0)
        probe.statusCode == 429 -> stringResource(R.string.diag_ui_st_too_many)
        else -> stringResource(R.string.diag_ui_st_refused, probe.statusCode ?: 0)
    }
}

@Composable
private fun PrivacyBoundaryCard(
    expanded: Boolean,
    onToggle: () -> Unit,
    privateData: PrivateDataStatus?,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    modifier = Modifier.size(36.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Symbols.Info,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.diag_ui_private_design),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        // PRIVATEPREFS03_PRIVATE_DATA_STATUS_V1: a lost key is visible without opening Details.
                        if (privateData != null && privateData.cannotOpen > 0) {
                            stringResource(R.string.diag_ui_cannot_open, privateData.cannotOpen)
                        } else {
                            stringResource(R.string.diag_ui_no_content)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = onToggle) {
                    Text(if (expanded) stringResource(R.string.diag_ui_hide) else stringResource(R.string.diag_ui_details))
                }
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = stringResource(R.string.diag_ui_private_details) +
                        (privateData?.let { "\n\n" + it.line() } ?: ""),
                    modifier = Modifier.padding(top = 10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticFilterChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    val cornerRadius by animateDpAsState(
        targetValue = if (selected) 18.dp else 10.dp,
        label = "diagnostic-filter-shape",
    )
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        shape = RoundedCornerShape(cornerRadius),
    )
}

@Composable
private fun SubsystemFilterSurface(
    selectedLabel: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                Symbols.FilterAlt,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                stringResource(R.string.diag_ui_subsystem),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                selectedLabel,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SubsystemSheetRow(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    // ISSUE219_SUBSYSTEM_FILTER_SAYS_WHICH_IS_SELECTED_V1: one radio row each
    // (LOWUI7), so TalkBack reads "selected" and the position in the list.
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        content = { Text(label) },
        trailingContent = {
            RadioButton(
                selected = selected,
                onClick = null,
            )
        },
    )
}

@Composable
private fun DiagnosticsEmptyState(filtered: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                modifier = Modifier.size(48.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        if (filtered) Symbols.FilterAlt else Symbols.History,
                        contentDescription = null,
                    )
                }
            }
            Text(
                text = if (filtered) stringResource(R.string.diag_ui_no_matching) else stringResource(R.string.diag_ui_no_events),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = if (filtered) {
                    stringResource(R.string.diag_ui_change_filters)
                } else {
                    stringResource(R.string.diag_ui_will_add)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun DiagnosticEventRow(
    event: DiagnosticEvent,
    index: Int,
    total: Int,
    modifier: Modifier = Modifier,
) {
    val shape = groupedRowShape(
        index = index,
        count = total,
        outer = MaterialTheme.shapes.extraLarge,
        inner = MaterialTheme.shapes.extraSmall,
    )
    val levelColors = diagnosticLevelColors(event.level)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Surface(
                modifier = Modifier.size(32.dp),
                shape = CircleShape,
                color = levelColors.container,
                contentColor = levelColors.content,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = when (event.level) {
                            DiagnosticLevel.INFO -> Symbols.Info
                            DiagnosticLevel.WARNING, DiagnosticLevel.ERROR -> Symbols.Error
                        },
                        contentDescription = diagnosticLevelLabel(event.level),
                        modifier = Modifier.size(17.dp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text(
                        diagnosticOperationLabel(event),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        diagnosticEventTime(event.timestampEpochMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Text(
                    "${diagnosticSubsystemLabel(event.subsystem)} · " +
                        event.outcome.name.lowercase(Locale.ROOT),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                event.failure?.let { failure ->
                    val detail = buildList {
                        failure.httpStatusCode?.let { add("HTTP $it") }
                        failure.transportKind?.let { add("Network $it") }
                        failure.protocolKind?.let { add("Response $it") }
                        failure.jsonPath?.let { add("Field $it") }
                        failure.localKind?.let { add("Local $it") }
                        failure.exceptionClass?.let { add("Exception $it") }
                        failure.providerCode?.let { add("Provider $it") }
                        failure.mediaCode?.let { add("Media $it") }
                        failure.retryable?.let { add("Retryable $it") }
                        failure.retryAfterMs?.let { add("Retry after ${it}ms") }
                        failure.networkValidated?.let { add("Network validated $it") }
                        failure.networkMetered?.let { add("Metered $it") }
                        failure.deviceIdle?.let { add("Device idle $it") }
                    }.joinToString(" · ")
                    if (detail.isNotBlank()) {
                        Text(
                            text = detail,
                            style = MaterialTheme.typography.labelSmall,
                            color = levelColors.content,
                        )
                    }
                }
                // DIAG04_EVENT_FIELDS_APPENDED_V1
                val eventDetail = listOfNotNull(
                    event.action?.let { "Action $it" },
                    event.appVersionFrom?.let { from -> event.appVersionTo?.let { to -> "Version $from → $to" } },
                    event.jankFrames?.let { jank -> event.frames?.let { frames -> "$jank of $frames frames slow" } },
                    event.worstFrameMs?.let { "Slowest frame $it ms" },
                    event.popularCommunities?.let { "Popular $it communities" },
                    event.searchedCommunities?.let { "Search $it communities" },
                    event.accountOver18?.let { "Account over 18 $it" },
                    event.accountSearchOver18?.let { "Account NSFW search $it" },
                ).joinToString(" · ")
                if (eventDetail.isNotBlank()) {
                    Text(
                        text = eventDetail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                event.scopeFingerprint?.let { scope ->
                    Text(
                        "Scope $scope",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosticReportPreviewSheet(
    report: StagedDiagnosticReport,
    canonicalDestinationsConfigured: Boolean,
    onClose: () -> Unit,
    onGitHubIssue: (() -> Unit)?,
    onEmail: (() -> Unit)?,
    onCopy: () -> Unit,
    onShare: () -> Unit,
) {
    val reportVerticalScroll = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.92f)
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.diag_ui_report_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    stringResource(R.string.diag_ui_preview_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onClose) {
                Icon(Symbols.Close, contentDescription = stringResource(R.string.all_close))
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
        ) {
            SelectionContainer {
                Text(
                    text = diagnosticReportPreview(report.text),
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(reportVerticalScroll)
                        .padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    softWrap = true,
                )
            }
        }

        onGitHubIssue?.let { openIssue ->
            Button(
                onClick = openIssue,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Text(stringResource(R.string.diag_ui_open_github))
            }
        }

        onEmail?.let { emailSupport ->
            Button(
                onClick = emailSupport,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                shape = MaterialTheme.shapes.extraLarge,
            ) {
                Text(stringResource(R.string.diag_ui_send_email))
            }
        }

        OutlinedButton(
            onClick = onCopy,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Icon(
                Symbols.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.diag_ui_copy))
        }

        Button(
            onClick = onShare,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Icon(
                Symbols.Storage,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(if (canonicalDestinationsConfigured) stringResource(R.string.diag_ui_share_other) else stringResource(R.string.diag_ui_share))
        }
    }
}

private data class DiagnosticLevelColorTokens(
    val container: androidx.compose.ui.graphics.Color,
    val content: androidx.compose.ui.graphics.Color,
)

@Composable
private fun diagnosticLevelColors(level: DiagnosticLevel): DiagnosticLevelColorTokens = when (level) {
    DiagnosticLevel.INFO -> DiagnosticLevelColorTokens(
        container = MaterialTheme.colorScheme.secondaryContainer,
        content = MaterialTheme.colorScheme.onSecondaryContainer,
    )
    DiagnosticLevel.WARNING -> DiagnosticLevelColorTokens(
        container = MaterialTheme.colorScheme.tertiaryContainer,
        content = MaterialTheme.colorScheme.onTertiaryContainer,
    )
    DiagnosticLevel.ERROR -> DiagnosticLevelColorTokens(
        container = MaterialTheme.colorScheme.errorContainer,
        content = MaterialTheme.colorScheme.onErrorContainer,
    )
}

private fun diagnosticOperationLabel(event: DiagnosticEvent): String = when (event.operation) {
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.APP_SESSION_STARTED -> "App session started"
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.VIEWPORT_ERROR_PRESENTED -> "Viewport error presented"
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.BLOCKING_ERROR_PRESENTED -> "Blocking error presented"
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.DEGRADED_ERROR_PRESENTED -> "Degraded warning presented"
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.INLINE_ERROR_PRESENTED -> "Inline error presented"
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.DIALOG_ERROR_PRESENTED -> "Error dialog presented"
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.BACKGROUND_SYNC_FAILED -> "Background sync failed"
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.BACKGROUND_AUTHORIZATION_REQUIRED -> "Background authorization required"
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.NOTIFICATION_POST_FAILED -> "Notification post failed"
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.DIAGNOSTICS_OPENED -> "Diagnostics opened"
    io.github.brealorg.subshell.data.diagnostics.DiagnosticOperation.REPORT_CREATED -> "Diagnostic report created"
    DiagnosticOperation.USER_INCIDENT_MARKED -> "User reported a problem"
    DiagnosticOperation.APP_CRASHED -> "subshell closed unexpectedly"
    DiagnosticOperation.APP_NATIVE_CRASHED -> "subshell closed unexpectedly (native)"
    DiagnosticOperation.APP_NOT_RESPONDING -> "subshell stopped responding"
    DiagnosticOperation.APP_UPDATED -> "subshell updated"
    DiagnosticOperation.LISTING_POST_SKIPPED -> "Unreadable post left out"
    DiagnosticOperation.UI_JANK_OBSERVED -> "Slow frames"
    DiagnosticOperation.NSFW_COMMUNITIES_NONE_OFFERED -> "Reddit offered no NSFW communities"
}

@Composable
private fun diagnosticLevelLabel(level: DiagnosticLevel): String = when (level) {
    DiagnosticLevel.INFO -> stringResource(R.string.diag_ui_level_info)
    DiagnosticLevel.WARNING -> stringResource(R.string.diag_ui_level_warning)
    DiagnosticLevel.ERROR -> stringResource(R.string.diag_ui_level_error)
}

private fun diagnosticSubsystemLabel(subsystem: DiagnosticSubsystem): String =
    subsystem.name
        .lowercase(Locale.ROOT)
        .replaceFirstChar { char -> char.titlecase(Locale.ROOT) }

// LOWUX3_DIAGNOSTIC_EVENTS_CARRY_THEIR_DATE_V1 (OCB-214): an event from
// yesterday read like one from today; events not from today show the date.
internal fun diagnosticEventTime(epochMs: Long, nowEpochMs: Long = System.currentTimeMillis()): String {
    val zone = java.time.ZoneId.systemDefault()
    val day = java.time.Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(nowEpochMs).atZone(zone).toLocalDate()
    val format = if (day == today) {
        DateFormat.getTimeInstance(DateFormat.MEDIUM)
    } else {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
    }
    return format.format(Date(epochMs))
}

private fun formatDiagnosticBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(Locale.US, bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.1f KB".format(Locale.US, bytes / 1024.0)
    else -> "$bytes B"
}

private fun diagnosticReportPreview(text: String): String =
    if (text.length <= MAX_REPORT_PREVIEW_CHARS) {
        text
    } else {
        text.take(MAX_REPORT_PREVIEW_CHARS) +
            "\n\n… preview truncated; the shared report holds all of it."
    }

private const val MAX_REPORT_PREVIEW_CHARS = 60_000
private const val ALL_FILTER = "ALL"
