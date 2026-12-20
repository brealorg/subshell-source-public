package io.github.brealorg.subshell.ui.screens

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.reading.READING_STATS_WINDOW_DAYS
import io.github.brealorg.subshell.data.reading.READING_WEEK_DAYS
import io.github.brealorg.subshell.data.reading.READING_YEAR_MONTHS
import io.github.brealorg.subshell.data.reading.ReadingDaySlot
import io.github.brealorg.subshell.data.reading.ReadingKeep
import io.github.brealorg.subshell.ui.symbols.Symbols
import java.time.LocalDate

private val exampleWeek: List<ReadingDaySlot> = LocalDate.of(2026, 12, 14).toEpochDay().let { monday ->
    listOf(52L, 75L, 38L, 44L, 90L, 61L, 47L).mapIndexed { index, minutes -> ReadingDaySlot(monday + index, minutes * 60L) }
}

private data class ExampleRow(val community: String?, @param:DrawableRes val picture: Int?, val minutes: Long)

private val exampleRows = listOf(
    ExampleRow(null, null, 150L),
    ExampleRow("homelab", R.drawable.media_homelab, 105L),
    ExampleRow("androiddev", R.drawable.media_android_desk, 60L),
)

/**
 * USAGEKEEP01_AN_EXAMPLE_SHOWS_WHAT_COUNTING_GIVES_V1 (owner 2026-12-19): made-up numbers in the page's
 * own chart and rows, so it always looks like the real page. Shown in the first setup and on the Usage
 * page while counting is off. Says it is an example and is one picture to TalkBack.
 */
@Composable
internal fun ReadingExample(modifier: Modifier = Modifier) {
    val description = stringResource(R.string.reading_example_description)
    Surface(
        modifier = modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(R.string.reading_example),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    pluralStringResource(R.plurals.reading_last_days, READING_WEEK_DAYS, READING_WEEK_DAYS),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    readingDurationLabel(exampleWeek.sumOf { it.seconds ?: 0L }).asString(),
                    style = MaterialTheme.typography.headlineMedium,
                )
            }
            ReadingDaysChart(exampleWeek, selectedDay = null, onSelect = null, modifier = Modifier.padding(horizontal = 16.dp))
            Column {
                val most = exampleRows.maxOf(ExampleRow::minutes)
                exampleRows.forEach { row ->
                    ReadingRowLayout(
                        icon = {
                            if (row.picture == null) {
                                ReadingSymbol(Symbols.Home)
                            } else {
                                Image(
                                    painterResource(row.picture),
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.size(40.dp).clip(CircleShape),
                                )
                            }
                        },
                        name = row.community?.let { stringResource(R.string.scr_r, it) } ?: stringResource(R.string.reading_home_row),
                        seconds = row.minutes * 60L,
                        counts = "",
                        share = row.minutes.toFloat() / most,
                    )
                }
            }
        }
    }
}

@Composable
internal fun readingKeepLabel(keep: ReadingKeep): String = when (keep) {
    ReadingKeep.DAYS_30 -> pluralStringResource(R.plurals.reading_days, READING_STATS_WINDOW_DAYS, READING_STATS_WINDOW_DAYS)
    ReadingKeep.MONTHS_3 -> pluralStringResource(R.plurals.reading_months, 3, 3)
    ReadingKeep.YEAR_1 -> stringResource(R.string.reading_keep_year)
    ReadingKeep.UNTIL_DELETED -> stringResource(R.string.reading_keep_until_deleted)
}

/** The same four choices in the first setup and on the Usage page. */
@Composable
internal fun ReadingKeepChoices(selected: ReadingKeep, onSelect: (ReadingKeep) -> Unit) {
    Column(Modifier.selectableGroup()) {
        ReadingKeep.entries.forEach { keep ->
            ListItem(
                content = { Text(readingKeepLabel(keep)) },
                leadingContent = { RadioButton(selected = keep == selected, onClick = null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.selectable(selected = keep == selected, role = Role.RadioButton) { onSelect(keep) },
            )
        }
    }
}

/** The label of a view in the page's 7 days / 30 days / 12 months row. */
@Composable
internal fun readingMonthsLabel(): String =
    pluralStringResource(R.plurals.reading_months, READING_YEAR_MONTHS, READING_YEAR_MONTHS)
