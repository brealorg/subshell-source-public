package io.github.brealorg.subshell.data.reading

import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.roundToInt

// READINGPAGE01_THE_PAGE_SHOWS_DAYS_FROM_THE_SAME_COUNTS_V1 (owner 2026-12-19): the counts were
// always kept per day; "Your reading" shows them per day, week and month. Nothing new is stored.

internal const val READING_WEEK_DAYS = 7

/** Under this much the week before, a percentage says nothing. */
internal const val READING_CHANGE_MIN_SECONDS = 10L * 60L

/** How many months the page's year has. */
internal const val READING_YEAR_MONTHS = 12

/** What the chart shows: a bar per day for a week or a month, or a bar per month for a year. */
internal enum class ReadingView { WEEK, MONTH, YEAR }

/**
 * One bar: a day, or a month by its first day. [seconds] is null before counting began: unknown, not
 * zero.
 */
internal data class ReadingDaySlot(val epochDay: Long, val seconds: Long?)

internal data class ReadingPeriod(
    /** Oldest first, one for every day of the period. */
    val slots: List<ReadingDaySlot>,
    val homeSeconds: Long,
    /** Most time first. */
    val communities: List<CommunityReading>,
    /** The days of the period that were counted, today included. */
    val countedDays: Int,
) {
    val totalSeconds: Long
        get() = homeSeconds + communities.sumOf(CommunityReading::seconds)

    val averageSecondsPerDay: Long
        get() = totalSeconds / countedDays.coerceAtLeast(1)
}

/** The last [dayCount] days, today last. */
internal fun ReadingSummary.lastDays(dayCount: Int): ReadingPeriod {
    val firstDay = lastEpochDay - dayCount + 1
    val days = byDay.filter { it.epochDay in firstDay..lastEpochDay }
    val secondsByDay = days.associate { it.epochDay to it.totalSeconds }
    return ReadingPeriod(
        slots = (firstDay..lastEpochDay).map { day ->
            ReadingDaySlot(day, if (day < firstEpochDay) null else secondsByDay[day] ?: 0L)
        },
        homeSeconds = days.sumOf(ReadingDay::homeSeconds),
        communities = sumCommunities(days.flatMap(ReadingDay::communities)),
        countedDays = countedDays(firstDay, lastEpochDay),
    )
}

private fun ReadingSummary.countedDays(firstDay: Long, lastDay: Long): Int =
    (minOf(lastDay, lastEpochDay) - maxOf(firstDay, firstEpochDay) + 1).coerceAtLeast(0L).toInt()

/** The twelve calendar months that end [yearsBack] years before the month of [day], oldest first. */
internal fun monthsOfYear(day: Long, yearsBack: Int): List<YearMonth> {
    val last = YearMonth.from(LocalDate.ofEpochDay(day)).minusYears(yearsBack.toLong())
    return (READING_YEAR_MONTHS - 1 downTo 0).map { last.minusMonths(it.toLong()) }
}

/**
 * USAGEKEEP01_A_BAR_A_MONTH_V1: twelve calendar months, the current one last; [yearsBack] goes back a
 * whole twelve months at a time.
 */
internal fun ReadingSummary.twelveMonths(yearsBack: Int): ReadingPeriod {
    val months = monthsOfYear(lastEpochDay, yearsBack)
    val daysByMonth = byDay.groupBy { YearMonth.from(LocalDate.ofEpochDay(it.epochDay)) }
    val days = months.flatMap { daysByMonth[it].orEmpty() }
    return ReadingPeriod(
        slots = months.map { month ->
            ReadingDaySlot(
                epochDay = month.atDay(1).toEpochDay(),
                seconds = if (month.atEndOfMonth().toEpochDay() < firstEpochDay) {
                    null
                } else {
                    daysByMonth[month].orEmpty().sumOf(ReadingDay::totalSeconds)
                },
            )
        },
        homeSeconds = days.sumOf(ReadingDay::homeSeconds),
        communities = sumCommunities(days.flatMap(ReadingDay::communities)),
        countedDays = countedDays(months.first().atDay(1).toEpochDay(), months.last().atEndOfMonth().toEpochDay()),
    )
}

/** Whether counts go further back than the twelve months of [yearsBack]. */
internal fun ReadingSummary.hasEarlierThan(yearsBack: Int): Boolean =
    monthsOfYear(lastEpochDay, yearsBack).first().atDay(1).toEpochDay() > firstEpochDay

/** One day, empty when nothing was read on it. */
internal fun ReadingSummary.onDay(epochDay: Long): ReadingDay =
    byDay.firstOrNull { it.epochDay == epochDay } ?: ReadingDay(epochDay, 0L, emptyList())

/** The month that begins on [firstDay], as one. */
internal fun ReadingSummary.inMonth(firstDay: Long): ReadingDay {
    val lastDay = YearMonth.from(LocalDate.ofEpochDay(firstDay)).atEndOfMonth().toEpochDay()
    val days = byDay.filter { it.epochDay in firstDay..lastDay }
    return ReadingDay(firstDay, days.sumOf(ReadingDay::homeSeconds), sumCommunities(days.flatMap(ReadingDay::communities)))
}

/**
 * READINGPAGE01_A_WEEK_IS_COMPARED_WITH_WHOLE_DAYS_V1: how many percent more (or fewer, below zero)
 * than the same weekdays the week before. Today is not over and the day counting began was not whole,
 * so neither is compared. Null until there is enough to compare.
 */
internal fun ReadingSummary.weekChangePercent(): Int? {
    val firstCompared = lastEpochDay - 2 * READING_WEEK_DAYS + 1
    if (unreadable || sinceEpochDay >= firstCompared) return null
    fun secondsIn(days: LongRange): Long = byDay.filter { it.epochDay in days }.sumOf(ReadingDay::totalSeconds)
    val before = secondsIn(firstCompared..lastEpochDay - READING_WEEK_DAYS - 1)
    if (before < READING_CHANGE_MIN_SECONDS) return null
    val now = secondsIn(lastEpochDay - READING_WEEK_DAYS + 1..lastEpochDay - 1)
    return ((now - before) * 100.0 / before).roundToInt()
}

/** The same community over several days as one, most time first. */
internal fun sumCommunities(readings: List<CommunityReading>): List<CommunityReading> =
    readings.groupBy(CommunityReading::communityName)
        .map { (name, parts) ->
            CommunityReading(
                communityName = name,
                opens = parts.sumOf(CommunityReading::opens),
                postOpens = parts.sumOf(CommunityReading::postOpens),
                seconds = parts.sumOf(CommunityReading::seconds),
            )
        }
        .sortedWith(
            compareByDescending<CommunityReading> { it.seconds }
                .thenByDescending { it.opens + it.postOpens }
                .thenBy { it.communityName },
        )
