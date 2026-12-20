package io.github.brealorg.subshell.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import io.github.brealorg.subshell.topics.CommunityTextReader
import io.github.brealorg.subshell.topics.CommunityTopics
import io.github.brealorg.subshell.topics.TopicGroup
import io.github.brealorg.subshell.topics.TopicSuggestionAnswers
import io.github.brealorg.subshell.ui.app.LocalCommunityTextReader
import io.github.brealorg.subshell.ui.app.TopicSuggestionAfterMute
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.screens.ContentFiltersScreen
import io.github.brealorg.subshell.ui.screens.TopicFilterActions
import io.github.brealorg.subshell.ui.screens.TopicSuggestionsInput
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** TOPICSUGGEST01: the suggestion cards on the Topics page and the notice after a mute. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class TopicSuggest01ComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val notices = ViewportErrorHostState()
    private var filters by mutableStateOf(ContentFilters())

    @Before
    fun setUp() = reset()

    @After
    fun tearDown() = reset()

    private fun reset() {
        CommunityTopics.store = null
        CommunityTopics.clear()
        TopicSuggestionAnswers.clear()
    }

    private fun count(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().size

    private fun scrollTo(text: String) {
        // What Reddit answered is kept off the main thread, so a card may come a moment later.
        composeRule.waitUntil(5_000) {
            runCatching { composeRule.onNode(hasScrollAction()).performScrollToNode(hasText(text)) }.isSuccess
        }
        composeRule.waitForIdle()
    }

    private fun showTopics(muted: List<String>, read: (List<String>) -> Map<String, CommunityTopics.Known>? = { null }) {
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(
                    LocalViewportErrorHostState provides notices,
                    LocalCommunityTextReader provides object : CommunityTextReader {
                        override suspend fun texts(account: String, names: List<String>) = read(names)
                        override suspend fun seenInAll(account: String) =
                            mapOf("genshin_impact" to CommunityTopics.Known("Genshin Impact"))
                    },
                ) {
                    ContentFiltersScreen(
                        filters = filters,
                        onAdd = { _, _, _ -> },
                        onRemove = { _, _, _ -> },
                        onBack = {},
                        topicActions = TopicFilterActions({}, {}, {}, {}),
                        topicSuggestions = TopicSuggestionsInput(
                            account = "account",
                            muted = muted,
                            onAdd = { words -> filters = words.fold(filters) { all, word -> all.addingTopic(word) } },
                            onUndo = { words -> filters = words.fold(filters) { all, word -> all.removingTopic(word) } },
                        ),
                        topicsRequested = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    @Test
    fun aSuggestionSaysWhyAndAddsTheWordsThatAreLeftAndUndoTakesThemBack() {
        CommunityTopics.record(listOf("animegirls" to "Anime girls"))
        showTopics(listOf("hololive", "HololiveEN", "VirtualVtubers", "anime_irl"))

        composeRule.onNodeWithText("VTubers").assertExists()
        composeRule.onNodeWithText("Matches 3 communities you muted").assertExists()
        assertEquals("one anime mute is no pattern", 0, count("Anime and manga"))
        composeRule.onNodeWithText("vtuber").assertIsSelected().performClick()
        scrollTo("Add")
        composeRule.onNodeWithText("Add").performClick()
        composeRule.waitForIdle()

        assertEquals(setOf("vtubers", "hololive", "nijisanji"), filters.topics)
        assertEquals("answered", 0, count("Matches 3 communities you muted"))
        composeRule.runOnIdle { assertNotNull(notices.currentRequest).also { notices.currentRequest!!.onRetry!!.invoke() } }
        composeRule.waitForIdle()
        assertEquals(emptySet<String>(), filters.topics)
        composeRule.onNodeWithText("Matches 3 communities you muted").assertExists()
    }

    @Test
    fun notInterestedTakesTheSuggestionAwayAndAddsNothing() {
        showTopics(listOf("furry_irl", "furrymemes", "furryart"))
        scrollTo("Not interested")
        composeRule.onNodeWithText("Not interested").performClick()
        composeRule.waitForIdle()
        assertEquals(0, count("Furry"))
        assertEquals(emptySet<String>(), filters.topics)
        assertEquals(setOf(TopicGroup.FURRY), TopicSuggestionAnswers.answered.keys)
        // TOPICSUGGEST02_AN_ANSWER_CAN_BE_TAKEN_BACK_V1
        composeRule.onNodeWithText("Show earlier suggestions · 1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Matches 3 communities you muted").assertExists()
        assertEquals(0, count("Show earlier suggestions · 1"))
    }

    @Test
    fun whatRedditSaysAboutTheMutedOnesBringsASuggestionAndSaysWhatElseItHides() {
        showTopics(listOf("one", "two", "three")) { names -> names.associateWith { CommunityTopics.Known("$it | a gacha game") } }
        scrollTo("Would also hide: r/genshin_impact")
        composeRule.onNodeWithText("Gacha games").assertExists()
    }

    @Test
    fun aMuteThatMakesAPatternLeadsToTheTopicsPageOnce() {
        val state = SubshellState()
        var opened = 0
        composeRule.setContent { TopicSuggestionAfterMute(state, notices, onOpenSettings = { opened += 1 }) }
        listOf("anime_irl", "Animemes").forEach {
            composeRule.runOnIdle { assertTrue(state.muteCommunity(it, null)) }
            composeRule.waitForIdle()
            assertNull(notices.currentRequest)
        }
        // TOPICSUGGEST02_ONLY_A_LASTING_MUTE_MAKES_A_PATTERN_V1
        composeRule.runOnIdle { assertTrue(state.muteCommunity("animenews", System.currentTimeMillis() + 3_600_000L)) }
        composeRule.waitForIdle()
        assertNull("a mute for an hour", notices.currentRequest)
        assertEquals(listOf("anime_irl", "animemes"), state.lastingMutedCommunityNames())
        composeRule.runOnIdle { state.muteCommunity("animegifs", null) }
        composeRule.waitForIdle()
        composeRule.runOnIdle { notices.currentRequest!!.onRetry!!.invoke() }
        assertTrue(state.topicsPageRequested)
        assertEquals(1, opened)
        composeRule.runOnIdle { state.muteCommunity("animenews", null) }
        composeRule.waitForIdle()
        assertNull(notices.currentRequest)
        assertFalse(state.contentFilters.topics.isNotEmpty())
    }
}
