package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.backup.SettingsBackupRepository
import io.github.brealorg.subshell.data.FakeSubshellRepository
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.reading.CommunityReading
import io.github.brealorg.subshell.data.reading.READING_STATS_HOME_TARGET
import io.github.brealorg.subshell.data.reading.ReadingKeep
import io.github.brealorg.subshell.data.reading.ReadingStats
import io.github.brealorg.subshell.data.reading.ReadingStatsStore
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.ui.SecondaryDestination
import io.github.brealorg.subshell.ui.SubshellApp
import io.github.brealorg.subshell.ui.SubshellState
import java.nio.file.Files
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** READINGPAGE01 (owner 2026-12-19): Usage is an area of Settings with a bar per day. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h2400dp")
class ReadingPage01ComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private var day = LocalDate.of(2026, 12, 14).toEpochDay()
    private val store = ReadingStatsStore(Files.createTempDirectory("reading-page").toFile(), today = { day })
    private val state = SubshellState()

    @After
    fun tearDown() {
        ReadingStats.installForTest(null)
    }

    private fun record(target: String, minutes: Long) =
        store.record(state.activeAccountId, target, opens = 1, seconds = minutes * 60)

    private fun count(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun show() {
        ReadingStats.installForTest(store)
        composeRule.setContent { UsageScreen(state, onBack = {}) }
        composeRule.waitUntil(5_000) { count("Clear") == 1 }
    }

    private fun twoDays() {
        store.setEnabled(true)
        record("pics", 30)
        day += 1
        record("news", 10)
        record(READING_STATS_HOME_TARGET, 20)
    }

    @Test
    fun aTapOnABarShowsThatDayAndAnotherTapTheWholeWeek() {
        twoDays()
        show()
        assertEquals(1, count("1 h"))
        assertEquals(1, count("30 min a day on average"))

        val monday = composeRule.onNodeWithContentDescription("Monday, December 14: 30 min")
        val barTop = monday.fetchSemanticsNode().boundsInRoot
        monday.performClick()
        assertEquals("the chart moved under the finger", barTop, monday.fetchSemanticsNode().boundsInRoot)
        assertEquals("the week's total is not read for one day", 0, count("30 min a day on average"))
        assertEquals(1, count("r/pics"))
        assertEquals(0, count("r/news"))
        assertEquals(0, count("Home feed"))

        monday.performClick()
        assertEquals(1, count("r/news"))
    }

    @Test
    fun theArrowsStopAtTheDaysThatWereCounted() {
        twoDays()
        show()
        composeRule.onNodeWithContentDescription("Monday, December 14: 30 min").performClick()
        composeRule.onNodeWithContentDescription("Previous day").assertIsNotEnabled()

        composeRule.onNodeWithContentDescription("Next day").performClick()

        composeRule.onNodeWithContentDescription("Next day").assertIsNotEnabled()
        assertEquals(1, count("r/news"))
        composeRule.onNodeWithText("Show all days").performClick()
        assertEquals(1, count("r/pics"))
    }

    @Test
    fun daysBeforeCountingBeganHaveNoBar() {
        twoDays()
        show()
        val bars = SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and hasContentDescription("December", substring = true)
        assertEquals(2, composeRule.onAllNodes(bars).fetchSemanticsNodes().size)
    }

    @Test
    fun turningTheSwitchOffAsksFirst() {
        twoDays()
        show()
        composeRule.onNodeWithText("Count my usage").performClick()
        composeRule.onNodeWithText("Turn off usage counts?").assertExists()
        assertEquals(true, store.enabled.value)

        composeRule.onNodeWithText("Cancel").performClick()
        assertEquals(true, store.enabled.value)

        composeRule.onNodeWithText("Count my usage").performClick()
        composeRule.onNodeWithText("Turn off").performClick()
        composeRule.waitUntil(5_000) { store.enabled.value == false }
    }

    @Test
    fun showAllOpensTheRestOfTheList() {
        store.setEnabled(true)
        (1..7L).forEach { record("community$it", 10 * it) }
        show()
        assertEquals(0, count("r/community1"))
        composeRule.onNodeWithText("Show all").performClick()
        assertEquals(1, count("r/community1"))
    }

    @Test
    fun hiddenCommunitiesAreOneRowWithoutNames() {
        val rows = readingRows(
            homeSeconds = 100,
            communities = listOf(CommunityReading("a", 1, 2, 90), CommunityReading("b", 3, 4, 80), CommunityReading("c", 0, 1, 50)),
            isHidden = { it != "c" },
        )
        assertEquals(
            listOf(
                ReadingRow(ReadingRowKind.HIDDEN, null, 170, 4, 6),
                ReadingRow(ReadingRowKind.HOME, null, 100, 0, 0),
                ReadingRow(ReadingRowKind.COMMUNITY, "c", 50, 0, 1),
            ),
            rows,
        )
    }

    private fun longCounts() {
        day = LocalDate.of(2025, 3, 10).toEpochDay()
        store.setEnabled(true)
        store.setKeep(ReadingKeep.UNTIL_DELETED)
        record("pics", 30)
        day = LocalDate.of(2026, 11, 10).toEpochDay()
        record("kotlin", 20)
        day = LocalDate.of(2026, 12, 14).toEpochDay()
        record("news", 10)
    }

    // USAGEKEEP01_A_BAR_A_MONTH_V1
    @Test
    fun theYearHasABarAMonthAndArrowsToEarlierYears() {
        longCounts()
        show()
        composeRule.onNodeWithText("12 months").performClick()
        composeRule.waitUntil(5_000) { count("Last 12 months") == 1 }
        assertEquals(1, count("r/kotlin"))
        composeRule.onNodeWithContentDescription("November 2026: 20 min").performClick()
        assertEquals(0, count("r/news"))
        composeRule.onNodeWithContentDescription("Next month").performClick()
        assertEquals(1, count("r/news"))
        composeRule.onNodeWithText("Show all months").performClick()

        composeRule.onNodeWithContentDescription("Later 12 months").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Earlier 12 months").performClick()
        composeRule.waitUntil(5_000) { count("r/pics") == 1 }
        assertEquals(0, count("r/news"))
        composeRule.onNodeWithContentDescription("Earlier 12 months").assertIsNotEnabled()
    }

    // USAGEKEEP01_KEEPING_LESS_ASKS_V1
    @Test
    fun keepingLessAsksBeforeItDeletesAndKeepingMoreDoesNot() {
        longCounts()
        show()
        composeRule.onNodeWithText("Keep the counts").performClick()
        composeRule.onNodeWithText("1 year").performClick()
        composeRule.onNodeWithText("Delete older counts?").assertExists()
        composeRule.onNodeWithText("Cancel").performClick()
        assertEquals(ReadingKeep.UNTIL_DELETED, store.keep.value)

        composeRule.onNodeWithText("Keep the counts").performClick()
        composeRule.onNodeWithText("1 year").performClick()
        composeRule.onNodeWithText("Delete").performClick()
        composeRule.waitUntil(5_000) { store.keep.value == ReadingKeep.YEAR_1 }

        composeRule.onNodeWithText("Keep the counts").performClick()
        composeRule.onNodeWithText("Until I delete them").performClick()
        composeRule.waitUntil(5_000) { store.keep.value == ReadingKeep.UNTIL_DELETED }
        assertEquals(0, count("Delete older counts?"))
    }

    @Test
    fun withThirtyDaysKeptThereIsNoYear() {
        twoDays()
        show()
        assertEquals(0, count("12 months"))
    }

    // USAGEKEEP01_AN_EXAMPLE_SHOWS_WHAT_COUNTING_GIVES_V1
    @Test
    fun thePageShowsAnExampleOnlyWhileCountingIsOff() {
        store.load()
        ReadingStats.installForTest(store)
        composeRule.setContent { UsageScreen(state, onBack = {}) }
        val example = "Example of the Usage page: a bar for each day and the time in each community"
        composeRule.onNodeWithContentDescription(example).assertExists()
        composeRule.onNodeWithText("Count my usage").performClick()
        composeRule.waitUntil(5_000) { count("Clear") == 1 }
        composeRule.onNodeWithContentDescription(example).assertDoesNotExist()
    }

    // READINGPAGE01_SETTINGS_KEEPS_ITS_PAGE_UNDER_ANOTHER_V1
    @Test
    fun backFromACommunityIsTheUsagePageAndANewVisitIsTheList() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        ensureWorkManagerInitialized(context)
        SettingsBackupRepository(context, appVersion = "test").dismissFolderOnboarding()
        val account = AccountSessionSummary(
            stableId = "reddit:test",
            username = "connected-user",
            source = AccountSessionSource.AUTHENTICATED,
            state = AccountSessionState.CONNECTED,
            providerLabel = "Reddit",
        )
        val app = SubshellState(
            repository = FakeSubshellRepository(),
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        store.setEnabled(true)
        store.record(app.activeAccountId, "pics", opens = 1, seconds = 600)
        ReadingStats.installForTest(store)
        composeRule.setContent {
            SubshellApp(videoPlaybackCoordinator = testVideoPlaybackCoordinator(context), state = app)
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { app.openSecondary(SecondaryDestination.SETTINGS) }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Usage").performClick()
        composeRule.waitUntil(5_000) { count("Count my usage") == 1 }

        composeRule.runOnIdle { app.openSubreddit("pics") }
        composeRule.waitForIdle()
        assertEquals(0, count("Count my usage"))
        composeRule.runOnIdle { app.navigateBack() }
        composeRule.waitUntil(5_000) { count("Count my usage") == 1 }

        composeRule.runOnIdle { app.openSubreddit("pics") }
        composeRule.waitForIdle()
        composeRule.runOnIdle { app.openSecondary(SecondaryDestination.SETTINGS) }
        composeRule.waitForIdle()
        assertEquals(0, count("Count my usage"))
        assertEquals(1, count("Browse by area"))
    }

    @Test
    fun theScaleIsRoundAndHoldsTheLongestDay() {
        assertEquals(10L, readingChartTopMinutes(0))
        assertEquals(60L, readingChartTopMinutes(60 * 60))
        assertEquals(120L, readingChartTopMinutes(60 * 60 + 1))
        assertEquals(180L, readingChartTopMinutes(153 * 60))
        assertEquals(1_440L, readingChartTopMinutes(24 * 60 * 60))
    }

    @Test
    fun usageIsAnAreaAndItsOldNameStillFindsIt() {
        assertEquals(SettingsDestination.ROOT, settingsDestinationParent(SettingsDestination.USAGE))
        listOf("usage", "your reading", "statistics").forEach { query ->
            assertTrue(query, "your-reading" in settingsSearchResult(query).itemKeys)
        }
    }
}
