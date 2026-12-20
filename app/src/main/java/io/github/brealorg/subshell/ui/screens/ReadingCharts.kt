package io.github.brealorg.subshell.ui.screens

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.reading.ReadingDaySlot
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** The top of the scale, in minutes: each halves into a round number for the middle line. */
private val READING_CHART_TOPS =
    // Up to a whole day, then a month's hours: 40, 60, 100, 200, 400 and 800.
    listOf(10L, 20L, 30L, 60L, 120L, 180L, 240L, 360L, 480L, 720L, 1_440L, 2_400L, 3_600L, 6_000L, 12_000L, 24_000L, 48_000L)

internal fun readingChartTopMinutes(mostSeconds: Long): Long {
    val minutes = (mostSeconds + 59L) / 60L
    return READING_CHART_TOPS.firstOrNull { it >= minutes } ?: READING_CHART_TOPS.last()
}

/** A date in the app's language with the parts of [skeleton] in that language's own order. */
@Composable
internal fun readingDateLabel(epochDay: Long, skeleton: String): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(epochDay, skeleton, locale) { readingDate(epochDay, skeleton, locale) }
}

private fun readingDate(epochDay: Long, skeleton: String, locale: Locale): String =
    LocalDate.ofEpochDay(epochDay)
        .format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale))

@Composable
internal fun readingDayTimeLabel(seconds: Long): String =
    if (seconds <= 0L) stringResource(R.string.reading_nothing_counted) else readingDurationLabel(seconds).asString()

/**
 * READINGPAGE01_ONE_BAR_A_DAY_V1: time per day, like Android's Digital Wellbeing. A tap chooses the
 * day and another tap lets it go. Days before counting began have no bar and cannot be chosen.
 * With [months] each bar is a month. Without [onSelect] it is a picture only.
 */
@Composable
internal fun ReadingDaysChart(
    slots: List<ReadingDaySlot>,
    selectedDay: Long?,
    onSelect: ((Long?) -> Unit)?,
    modifier: Modifier = Modifier,
    months: Boolean = false,
) {
    val topMinutes = readingChartTopMinutes(slots.maxOfOrNull { it.seconds ?: 0L } ?: 0L)
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(READING_CHART_HEIGHT)
                    .drawBehind {
                        listOf(0f, size.height / 2f, size.height).forEach { y ->
                            drawLine(lineColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                        }
                    },
            ) {
                slots.forEach { slot ->
                    ReadingDayBar(
                        slot = slot,
                        topMinutes = topMinutes,
                        selected = slot.epochDay == selectedDay,
                        faded = selectedDay != null && slot.epochDay != selectedDay,
                        dateSkeleton = if (months) "MMMMy" else "EEEEdMMMM",
                        onClick = onSelect?.let { select -> { select(slot.epochDay.takeUnless { it == selectedDay }) } },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            ReadingSlotLabels(slots, months)
        }
        Column(Modifier.height(READING_CHART_HEIGHT).clearAndSetSemantics {}) {
            listOf(topMinutes, topMinutes / 2L).forEach { minutes ->
                Box(Modifier.weight(1f)) {
                    Text(
                        readingDurationLabel(minutes * 60L).asString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = labelColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadingDayBar(
    slot: ReadingDaySlot,
    topMinutes: Long,
    selected: Boolean,
    faded: Boolean,
    dateSkeleton: String,
    onClick: (() -> Unit)?,
    modifier: Modifier,
) {
    val seconds = slot.seconds
    if (seconds == null) {
        Box(modifier.fillMaxHeight())
        return
    }
    val description = stringResource(
        R.string.reading_day_and_time,
        readingDateLabel(slot.epochDay, dateSkeleton),
        readingDayTimeLabel(seconds),
    )
    Box(
        modifier
            .fillMaxHeight()
            .then(if (onClick != null) Modifier.selectable(selected = selected, onClick = onClick) else Modifier)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.BottomCenter,
    ) {
        if (seconds > 0L) {
            Box(
                Modifier
                    .widthIn(max = 40.dp)
                    .fillMaxWidth(0.7f)
                    // A day with a little reading is still seen.
                    .fillMaxHeight((seconds / (topMinutes * 60f)).coerceIn(0.02f, 1f))
                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                    .background(
                        if (faded) MaterialTheme.colorScheme.primary.copy(alpha = 0.38f) else MaterialTheme.colorScheme.primary,
                    ),
            )
        }
    }
}

/** A week and a year have a letter under each bar; a month a date under every sixth. The bars say it aloud. */
@Composable
private fun ReadingSlotLabels(slots: List<ReadingDaySlot>, months: Boolean) {
    val locale = LocalConfiguration.current.locales[0]
    val letters = months || slots.size <= 7
    Row(Modifier.fillMaxWidth().padding(top = 4.dp).clearAndSetSemantics {}) {
        slots.chunked(if (letters) 1 else 6).forEach { group ->
            val day = group.first().epochDay
            Text(
                text = when {
                    months -> LocalDate.ofEpochDay(day).month.getDisplayName(TextStyle.NARROW_STANDALONE, locale)
                    letters -> LocalDate.ofEpochDay(day).dayOfWeek.getDisplayName(TextStyle.NARROW_STANDALONE, locale)
                    else -> readingDateLabel(day, "dMMM")
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = if (letters) TextAlign.Center else TextAlign.Start,
                maxLines = 1,
                modifier = Modifier.weight(group.size.toFloat()),
            )
        }
    }
}

/** How much of the most-read row this one is. Its time is said in words beside it. */
@Composable
internal fun ReadingShareBar(share: Float, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        Box(
            Modifier
                .fillMaxWidth(share.coerceIn(0.01f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(percent = 50))
                .background(MaterialTheme.colorScheme.primary),
        )
    }
}

private val READING_CHART_HEIGHT = 160.dp
