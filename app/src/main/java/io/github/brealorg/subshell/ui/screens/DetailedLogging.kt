package io.github.brealorg.subshell.ui.screens

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.diagnostics.DetailedLogMode
import io.github.brealorg.subshell.data.diagnostics.DetailedLogState
import io.github.brealorg.subshell.data.diagnostics.DetailedLogSummary
import io.github.brealorg.subshell.ui.symbols.Symbols

/*
 * DIAGDETAIL02_EVERY_WAY_IN_PASSES_A_WARNING_V1 (owner 2026-12-17: "før man sender inn så får man
 * en TYDELIG varsel ... bruke advarsels-designet til appen så bruker da gir en dobbeltbekreftelse";
 * "to alternativer ... 24 timer ... og en for permanent på, men da med TYDELIGE advarsler"):
 * turning the detailed log on, keeping it always on and sharing it each pass the app's warning
 * dialog (Material's AlertDialog with the warning symbol and the confirm action in the error
 * colour, as Block and Spam). Always-on and sharing also need a box ticked before the red action
 * can be pressed. Cancel is always the safe, ordinary action. Translated (Diagnostics itself is
 * English): these texts are what protect a reader who is not troubleshooting.
 */

internal enum class DetailedLoggingDialog { NONE, DAY, ALWAYS, SHARE }

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun DetailedLoggingCard(
    state: DetailedLogState,
    entries: Int,
    onTurnOnForADay: () -> Unit,
    onKeepOn: () -> Unit,
    onTurnOff: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val warning = state.mode == DetailedLogMode.ALWAYS
    Surface(
        modifier = modifier.fillMaxWidth().testTag("detailed-logging-card"),
        shape = MaterialTheme.shapes.large,
        color = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = if (warning) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    modifier = Modifier.size(36.dp),
                    shape = CircleShape,
                    color = if (state.on) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = if (state.on) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Symbols.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
                    }
                }
                Text(
                    stringResource(R.string.diag_detailed_title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
            }
            val statusText = when (state.mode) {
                DetailedLogMode.OFF -> stringResource(R.string.diag_detailed_off_body)
                DetailedLogMode.DAY -> stringResource(R.string.diag_detailed_on_until, detailedLogTime(state.untilEpochMs))
                DetailedLogMode.ALWAYS -> stringResource(R.string.diag_detailed_always_on)
            }
            Text(statusText, style = MaterialTheme.typography.bodyMedium)
            if (state.on) {
                Text(
                    stringResource(R.string.diag_detailed_entries, entries),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (!state.on) {
                    FilledTonalButton(onClick = onTurnOnForADay) {
                        Text(stringResource(R.string.diag_detailed_turn_on_day))
                    }
                    TextButton(onClick = onKeepOn) {
                        Text(stringResource(R.string.diag_detailed_keep_on))
                    }
                } else {
                    FilledTonalButton(onClick = onShare, enabled = entries > 0) {
                        Text(stringResource(R.string.diag_detailed_share))
                    }
                    OutlinedButton(onClick = onTurnOff) {
                        Text(stringResource(R.string.diag_detailed_turn_off))
                    }
                }
            }
        }
    }
}

/** DIAGDETAIL02_EVERY_WAY_IN_PASSES_A_WARNING_V1: turning on, for a day or for good. */
@Composable
internal fun DetailedLoggingEnableDialog(
    always: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    var understood by rememberSaveable(always) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Symbols.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = {
            Text(
                stringResource(if (always) R.string.diag_detailed_always_title else R.string.diag_detailed_enable_title),
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(if (always) R.string.diag_detailed_always_body else R.string.diag_detailed_enable_body))
                if (always) {
                    UnderstoodRow(
                        checked = understood,
                        label = stringResource(R.string.diag_detailed_always_check),
                        onChange = { understood = it },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !always || understood,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Text(stringResource(if (always) R.string.diag_detailed_always_confirm else R.string.diag_detailed_enable_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.diag_detailed_cancel)) }
        },
    )
}

/**
 * DIAGDETAIL02_EVERY_WAY_IN_PASSES_A_WARNING_V1: before sharing, what this log holds in numbers,
 * the whole text on request, and a box to tick before Share anyway.
 */
@Composable
internal fun DetailedLogShareDialog(
    summary: DetailedLogSummary,
    text: String,
    onShare: () -> Unit,
    onDismiss: () -> Unit,
) {
    var understood by rememberSaveable { mutableStateOf(false) }
    var shown by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Symbols.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(R.string.diag_detailed_share_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.diag_detailed_share_body))
                Text(stringResource(R.string.diag_detailed_share_contains), fontWeight = FontWeight.SemiBold)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    CountRow(stringResource(R.string.diag_detailed_count_entries), summary.entries)
                    CountRow(stringResource(R.string.diag_detailed_count_addresses), summary.addresses)
                    CountRow(stringResource(R.string.diag_detailed_count_communities), summary.communities)
                    CountRow(stringResource(R.string.diag_detailed_count_posts), summary.postIds)
                    CountRow(stringResource(R.string.diag_detailed_count_traces), summary.traces)
                }
                TextButton(onClick = { shown = !shown }) {
                    Icon(Symbols.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(
                        stringResource(if (shown) R.string.diag_detailed_hide else R.string.diag_detailed_show),
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                if (shown) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).testTag("detailed-log-text"),
                    ) {
                        // REVIEW114_THE_PREVIEW_LAYS_OUT_ONLY_WHAT_IS_ON_SCREEN_V1 (review of
                        // everything since 1.0.14): the whole log, up to 2 MB, was one Text, measured
                        // in full on the main thread; now one lazy row per line.
                        val lines = remember(text) { text.lines() }
                        LazyColumn(contentPadding = PaddingValues(10.dp)) {
                            items(lines.size) { index ->
                                Text(
                                    lines[index],
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
                UnderstoodRow(
                    checked = understood,
                    label = stringResource(R.string.diag_detailed_share_check),
                    onChange = { understood = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onShare,
                enabled = understood,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Text(stringResource(R.string.diag_detailed_share_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.diag_detailed_cancel)) }
        },
    )
}

@Composable
private fun CountRow(label: String, count: Int) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(count.toString(), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun UnderstoodRow(checked: Boolean, label: String, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, modifier = Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * DIAGDETAIL02_THE_END_SAYS_WHICH_DAY_V1 (seen on the Pixel 6): 24 hours from now is the same
 * clock time, so "on until 20:45" read as now; the weekday comes with it.
 */
@Composable
internal fun detailedLogTime(epochMs: Long?): String {
    val context = LocalContext.current
    return epochMs?.let {
        DateUtils.formatDateTime(
            context,
            it,
            DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY,
        )
    } ?: "?"
}
