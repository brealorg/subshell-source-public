package io.github.brealorg.subshell.data.reading

import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.cache.SoftwareAesCipher
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** USAGEKEEP01 (owner 2026-12-19): the reader chooses how long the counts are kept; one file a month. */
class UsageKeep01StoreTest {
    private val directory: File = Files.createTempDirectory("usagekeep01").toFile()
    private var day = date(2026, 12, 19)

    @After
    fun clean() {
        directory.deleteRecursively()
    }

    private fun date(year: Int, month: Int, dayOfMonth: Int) = LocalDate.of(year, month, dayOfMonth).toEpochDay()

    private fun sealed(key: Int = 1, failToSeal: Boolean = false): CachePayloadSeal =
        CipherCachePayloadSeal(SoftwareAesCipher(key, failToSeal = failToSeal))

    private fun store(seal: CachePayloadSeal = CachePayloadSeal.Plain) =
        ReadingStatsStore(directory, today = { day }, sealOf = { seal })

    private fun countFiles() = directory.list().orEmpty().filter { it.endsWith(".log") }.sorted()

    private fun names(store: ReadingStatsStore) = store.summary("a").communities.map { it.communityName }.sorted()

    /** What 1.0.15 left behind: every day in one file and no keep time. */
    private fun olderBuild(since: Long, vararg days: Pair<Long, String>) {
        val account = ReadingStatsStore.accountKey("a")
        File(directory, "settings-v1.txt").writeText("enabled=true\nsince=$since\n")
        File(directory, "days-v1.log").writeText(days.joinToString("") { (epochDay, name) -> "D|$epochDay|$account|$name|1|2|60\n" })
    }

    private fun readEveryMonthFor(store: ReadingStatsStore, months: Int) {
        val last = LocalDate.ofEpochDay(day)
        for (back in months downTo 0) {
            day = last.minusMonths(back.toLong()).toEpochDay()
            store.record("a", "m$back", opens = 1, seconds = 60)
        }
    }

    @Test
    fun theOlderFileIsSplitIntoMonthsAndNothingIsLost() {
        olderBuild(since = date(2026, 10, 1), date(2026, 11, 25) to "november", date(2026, 12, 2) to "december")

        val store = store(sealed())
        assertEquals(listOf("december", "november"), names(store))

        assertEquals(listOf("days-2026-11.log", "days-2026-12.log"), countFiles())
        assertTrue(File(directory, "days-2026-11.log").readText().startsWith(CachePayloadSeal.SEALED_PREFIX))
        assertEquals(ReadingKeep.DAYS_30, store.keep.value)
        assertEquals(listOf("december", "november"), names(store(sealed())))
    }

    /** REVIEW115_COUNTS_THAT_COULD_NOT_BE_SAVED_ARE_TRIED_AGAIN_V1 */
    @Test
    fun countsThatCouldNotBeSealedSurviveMidnightAndANewMonth() {
        for ((evening, nextDay) in listOf(
            date(2026, 11, 20) to date(2026, 11, 21),
            date(2026, 11, 30) to date(2026, 12, 1),
        )) {
            directory.listFiles().orEmpty().forEach { it.delete() }
            day = evening - 40
            var working = true
            val good = sealed()
            val failing = sealed(failToSeal = true)
            val seal = object : CachePayloadSeal by good {
                override fun seal(plain: String, place: String) = (if (working) good else failing).seal(plain, place)
            }
            val store = store(seal).apply { setEnabled(true) }
            day = evening
            store.record("a", "before", opens = 1, seconds = 60)
            working = false
            store.record("a", "evening", opens = 1, seconds = 60)
            day = nextDay
            assertEquals("shown while unsaved", listOf("before", "evening"), names(store))
            working = true
            store.record("a", "morning", opens = 1, seconds = 60)
            assertEquals("saved", listOf("before", "evening", "morning"), names(store(sealed())))
        }
    }

    @Test
    fun aMoveThatWasCutShortIsDoneAgainAndCountsNothingTwice() {
        olderBuild(since = date(2026, 12, 1), date(2026, 12, 2) to "pics")
        val old = File(directory, "days-v1.log").readText()
        store().load()
        File(directory, "days-v1.log").writeText(old)

        assertEquals(60L, store().summary("a").communities.single().seconds)
    }

    @Test
    fun anOlderFileThatCannotBeMovedIsLeftAndNothingIsCountedOverIt() {
        olderBuild(since = date(2026, 12, 1), date(2026, 12, 2) to "pics")
        val store = store(sealed(failToSeal = true))
        store.record("a", "news", opens = 1, seconds = 60)

        assertTrue(store.summary("a").unreadable)
        assertEquals(listOf("days-v1.log"), countFiles())
        assertEquals(listOf("pics"), names(store(sealed())))
    }

    @Test
    fun onlyTheCurrentMonthIsWrittenWhenSomethingIsCounted() {
        val store = store(sealed())
        store.setEnabled(true)
        store.setKeep(ReadingKeep.YEAR_1)
        readEveryMonthFor(store, 2)
        val before = File(directory, "days-2026-10.log").readText()
        val current = File(directory, "days-2026-12.log").readText()

        store.record("a", "pics", seconds = 60)

        assertEquals(before, File(directory, "days-2026-10.log").readText())
        assertFalse(current == File(directory, "days-2026-12.log").readText())
    }

    @Test
    fun eachChoiceKeepsItsOwnDaysAndIsRememberedByANewStore() {
        day = date(2026, 12, 19)
        assertEquals(date(2026, 11, 20), ReadingKeep.DAYS_30.firstDay(day))
        assertEquals(date(2026, 9, 20), ReadingKeep.MONTHS_3.firstDay(day))
        assertEquals(date(2025, 12, 20), ReadingKeep.YEAR_1.firstDay(day))

        val store = store()
        day = date(2024, 5, 19)
        store.setEnabled(true)
        store.setKeep(ReadingKeep.UNTIL_DELETED)
        day = date(2026, 12, 19)
        readEveryMonthFor(store, 30)
        assertEquals(31, store.summary("a").communities.size)
        assertEquals(ReadingKeep.UNTIL_DELETED, store().apply { load() }.keep.value)

        store.setKeep(ReadingKeep.YEAR_1)
        assertEquals(12, store().summary("a").communities.size)
        store.setKeep(ReadingKeep.MONTHS_3)
        assertEquals(3, countFiles().size)
        store.setKeep(ReadingKeep.DAYS_30)
        assertEquals(listOf("days-2026-12.log"), countFiles())
    }

    @Test
    fun daysThatWereDeletedAreUnknownAfterwardsNotEmpty() {
        val store = store()
        day = date(2026, 8, 1)
        store.setEnabled(true)
        store.record("a", "old", seconds = 60)
        day = date(2026, 12, 19)
        store.record("a", "new", seconds = 60)
        store.setKeep(ReadingKeep.UNTIL_DELETED)

        val summary = store().summary("a")
        assertEquals(date(2026, 11, 20), summary.sinceEpochDay)
        assertNull(summary.twelveMonths(0).slots[7].seconds)
    }

    @Test
    fun theDayTheLimitFallsInIsDeletedAlsoInsideTheMonthBeingCounted() {
        val store = store()
        day = date(2027, 1, 1)
        store.setEnabled(true)
        store.record("a", "first", seconds = 60)
        store.record("a", "stays", seconds = 60)
        day = date(2027, 1, 2)
        store.record("a", "stays", seconds = 60)
        day = date(2027, 1, 31)
        store.record("a", "last", seconds = 60)

        assertEquals(listOf("last", "stays"), names(store()))
        assertFalse(File(directory, "days-2027-01.log").readText().contains("|first|"))
    }

    @Test
    fun turningOffAndClearDeleteEveryMonthAndKeepTheChoice() {
        val store = store()
        store.setEnabled(true)
        store.setKeep(ReadingKeep.YEAR_1)
        readEveryMonthFor(store, 3)
        store.clear()
        assertTrue(countFiles().isEmpty())
        store.record("a", "pics", seconds = 60)
        store.setEnabled(false)
        assertTrue(countFiles().isEmpty())
        assertEquals(ReadingKeep.YEAR_1, store().apply { load() }.keep.value)
    }

    @Test
    fun aMonthThatCannotBeOpenedIsNotShownAsNothing() {
        val store = store(sealed())
        store.setEnabled(true)
        readEveryMonthFor(store, 0)
        assertTrue(store(sealed(key = 2)).summary("a").unreadable)
        assertEquals(listOf("m0"), names(store(sealed())))
    }

    @Test
    fun aMonthsFileInAnotherMonthsPlaceCountsForNothing() {
        val store = store()
        store.setEnabled(true)
        store.setKeep(ReadingKeep.UNTIL_DELETED)
        store.record("a", "pics", seconds = 60)
        File(directory, "days-2026-12.log").copyTo(File(directory, "days-2026-11.log"))
        day = date(2026, 12, 20)
        assertEquals(60L, store().summary("a").communities.single().seconds)
    }

    @Test
    fun aVisitLongAgoDoesNotKeepACommunityOffTheSuggestions() {
        val store = store()
        day = date(2026, 6, 1)
        store.setEnabled(true)
        store.setKeep(ReadingKeep.UNTIL_DELETED)
        store.record("a", "old", opens = 1)
        day = date(2026, 12, 19)
        store.record("a", "new", opens = 1)

        val summary = store.summary("a")
        assertFalse(summary.hasRead("old"))
        assertTrue(summary.hasRead("New"))
        assertEquals(30, summary.suggestionDays)
    }

    // USAGEKEEP01_ONLY_THE_MONTHS_SHOWN_ARE_READ_V1
    @Test
    fun onlyTheMonthsThatAreShownAreOpened() {
        val opened = mutableListOf<String>()
        val counting = object : CachePayloadSeal by CachePayloadSeal.Plain {
            override fun open(stored: String, place: String): String = stored.also { opened += it }
        }
        val writer = store()
        day = date(2024, 5, 19)
        writer.setEnabled(true)
        writer.setKeep(ReadingKeep.UNTIL_DELETED)
        day = date(2026, 12, 19)
        readEveryMonthFor(writer, 30)

        val week = store(counting).summary("a", everything = false)
        assertEquals("November and December", 2, opened.size)
        assertEquals("the start is known without opening it", date(2024, 5, 19), week.firstEpochDay)
        opened.clear()
        val year = store(counting).summary("a", yearsBack = 1)
        assertEquals("a year and the last 30 days", 14, opened.size)
        assertEquals(12, year.twelveMonths(1).communities.size)
        assertEquals(60L, year.lastDays(7).totalSeconds)
    }

    @Test
    fun twelveMonthsEndWithTheCurrentOneAndGoBackAYearAtATime() {
        val store = store()
        day = date(2025, 3, 10)
        store.setEnabled(true)
        store.setKeep(ReadingKeep.UNTIL_DELETED)
        store.record("a", "march", seconds = 600)
        day = date(2026, 12, 1)
        store.record("a", "december", seconds = 120)
        day = date(2026, 12, 19)
        store.record("a", "december", seconds = 60)

        val summary = store.summary("a")
        val year = summary.twelveMonths(0)
        assertEquals(12, year.slots.size)
        assertEquals(ReadingDaySlot(date(2026, 1, 1), 0L), year.slots.first())
        assertEquals(ReadingDaySlot(date(2026, 12, 1), 180L), year.slots.last())
        assertEquals(LocalDate.ofEpochDay(day).dayOfYear, year.countedDays)
        assertEquals(180L, summary.inMonth(date(2026, 12, 1)).totalSeconds)
        assertTrue(summary.hasEarlierThan(0))

        val before = summary.twelveMonths(1)
        assertEquals(listOf(null, null, 600L), before.slots.take(3).map { it.seconds })
        assertEquals(listOf("march"), before.communities.map { it.communityName })
        assertEquals(297, before.countedDays)
        assertFalse(summary.hasEarlierThan(1))
    }
}
