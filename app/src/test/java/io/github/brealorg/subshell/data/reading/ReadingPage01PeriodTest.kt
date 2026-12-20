package io.github.brealorg.subshell.data.reading

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** READINGPAGE01: days, week and month come from the per-day counts already kept. */
class ReadingPage01PeriodTest {
    private var day = 20_000L
    private val store = ReadingStatsStore(Files.createTempDirectory("reading-page").toFile(), today = { day })

    private fun read(onDay: Long, target: String = "pics", minutes: Long) {
        day = onDay
        store.record("me", target, opens = 1, seconds = minutes * 60)
    }

    @Test
    fun daysBeforeCountingBeganAreUnknownAndEmptyDaysAreZero() {
        store.setEnabled(true)
        read(20_000, minutes = 10)
        read(20_002, READING_STATS_HOME_TARGET, minutes = 5)

        val week = store.summary("me").lastDays(7)

        assertEquals((19_996L..20_002L).toList(), week.slots.map { it.epochDay })
        assertEquals(listOf(null, null, null, null, 600L, 0L, 300L), week.slots.map { it.seconds })
        assertEquals(900L, week.totalSeconds)
        assertEquals(300L, week.averageSecondsPerDay)
    }

    @Test
    fun theWeekLeavesOutOlderDaysAndTheMonthAddsThemUp() {
        store.setEnabled(true)
        read(20_000, minutes = 10)
        read(20_010, minutes = 20)
        read(20_010, "news", minutes = 25)

        val summary = store.summary("me")

        assertEquals(listOf("news" to 1_500L, "pics" to 1_200L), summary.lastDays(7).communities.map { it.communityName to it.seconds })
        assertEquals(listOf("pics" to 1_800L, "news" to 1_500L), summary.lastDays(30).communities.map { it.communityName to it.seconds })
        assertEquals(2, summary.lastDays(30).communities.first().opens)
        assertEquals(600L, summary.onDay(20_000).totalSeconds)
        assertEquals(0L, summary.onDay(20_005).totalSeconds)
    }

    @Test
    fun anotherAccountsDaysAreNotShown() {
        store.setEnabled(true)
        read(20_000, minutes = 10)

        assertEquals(0L, store.summary("other").lastDays(7).totalSeconds)
    }

    @Test
    fun theWeekIsComparedWithTheSameWholeDaysTheWeekBefore() {
        store.setEnabled(true)
        // Today is 20_020: 20_014..20_019 against 20_007..20_012.
        read(20_007, minutes = 40)
        read(20_012, minutes = 60)
        read(20_013, minutes = 500)
        read(20_014, minutes = 50)
        read(20_019, minutes = 25)
        read(20_020, minutes = 500)

        assertEquals(-25, store.summary("me").weekChangePercent())
    }

    @Test
    fun nothingIsComparedBeforeTwoWholeWeeks() {
        store.setEnabled(true)
        read(20_001, minutes = 60)
        day = 20_013
        assertNull(store.summary("me").weekChangePercent())
        day = 20_014
        assertEquals(-100, store.summary("me").weekChangePercent())
    }

    @Test
    fun aNearlyEmptyWeekBeforeGivesNoPercentage() {
        store.setEnabled(true)
        read(20_010, minutes = 9)
        read(20_019, minutes = 60)
        day = 20_020

        assertNull(store.summary("me").weekChangePercent())
    }
}
