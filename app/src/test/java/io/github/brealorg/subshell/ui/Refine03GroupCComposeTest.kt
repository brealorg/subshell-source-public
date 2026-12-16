package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.FakeSubshellRepository
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.ModeratorReportTarget
import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem
import io.github.brealorg.subshell.data.account.SavedLibraryUiEntry
import io.github.brealorg.subshell.data.account.SavedLibraryUiFolder
import io.github.brealorg.subshell.data.account.SavedLibraryUiState
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.offline.OfflineChoicesStore
import io.github.brealorg.subshell.offline.OfflineCopyShown
import io.github.brealorg.subshell.offline.OfflineSource
import io.github.brealorg.subshell.offline.OfflineSourceKind
import io.github.brealorg.subshell.ui.components.LocalRevealedFilterReason
import io.github.brealorg.subshell.ui.components.ModeratorActionsSheet
import io.github.brealorg.subshell.ui.components.OfflineCopyRow
import io.github.brealorg.subshell.ui.components.OfflineSourceMenuItems
import io.github.brealorg.subshell.ui.components.PostCard
import io.github.brealorg.subshell.ui.components.SavedLibraryHost
import io.github.brealorg.subshell.ui.components.revealedFilterReason
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.screens.privateNoteItems
import io.github.brealorg.subshell.ui.screens.selectOnLongPress
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** REFINE03 group C, what the reader sees and taps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Refine03GroupCComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val sealBefore = io.github.brealorg.subshell.data.cache.CachePayloadSeal.production

    @org.junit.Before
    fun softwareSeal() {
        io.github.brealorg.subshell.data.cache.CachePayloadSeal.production = {
            io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal(io.github.brealorg.subshell.data.cache.SoftwareAesCipher(keyByte = 1))
        }
    }

    @org.junit.After
    fun restoreSeal() {
        io.github.brealorg.subshell.data.cache.CachePayloadSeal.production = sealBefore
    }

    private val notices = ViewportErrorHostState()
    private val account = AccountSessionSummary("reddit:c", "reader", AccountSessionSource.AUTHENTICATED, AccountSessionState.CONNECTED, "Reddit")
    private val post = Post(
        id = "t3_one",
        community = "r/test",
        author = "someone",
        age = "1h",
        title = "A link post",
        score = 1,
        comments = 0,
        kind = PostKind.LINK,
        domain = "example.com",
    )

    private fun state(tags: MutableMap<String, Map<String, UserTag>> = mutableMapOf()) = SubshellState(
        repository = FakeSubshellRepository(),
        initialAccountSessions = listOf(account),
        initialActiveAccountId = account.stableId,
        initialInteractionSideConfigured = true,
        loadUserTags = { id -> tags[id].orEmpty() },
        persistUserTags = { id, value -> tags[id] = value },
    )

    private fun shown(content: @androidx.compose.runtime.Composable () -> Unit) {
        ensureWorkManagerInitialized(context)
        val coordinator = testVideoPlaybackCoordinator(context)
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(
                    LocalVideoPlaybackCoordinator provides coordinator,
                    LocalViewportErrorHostState provides notices,
                ) { content() }
            }
        }
        composeRule.waitForIdle()
    }

    /** REFINE03_THE_POST_MENU_FILTERS_ITS_AUTHOR_DOMAIN_OR_FLAIR_V1 */
    @Test
    fun filterInThePostMenuAddsTheDomainWithUndo() {
        val state = state()
        shown { PostCard(post = post, state = state, onOpen = {}) }
        composeRule.onNodeWithContentDescription("Post actions").performClick()
        composeRule.onNodeWithText("Filter…").performClick()
        composeRule.onNodeWithText("Posts by u/someone").assertExists()
        composeRule.onNodeWithText("Links to example.com").performClick()
        composeRule.waitForIdle()
        assertTrue(state.contentFilters.hides(post))
        assertEquals(setOf("example.com"), state.contentFilters.entries(ContentFilterType.DOMAIN))

        assertEquals("Filtered", notices.currentRequest?.presentation?.title?.s)
        composeRule.runOnIdle { notices.retryCurrent() }
        composeRule.waitForIdle()
        assertFalse("Undo takes it out again", state.contentFilters.hides(post))
    }

    /** REFINE03_A_SHOWN_FILTERED_POST_SAYS_WHICH_FILTER_V1 */
    @Test
    fun aRevealedPostSaysWhichFilterAndOthersSayNothing() {
        val state = state()
        state.addContentFilter(ContentFilterType.USER, "someone")
        val other = post.copy(id = "t3_two", author = "other", title = "Not filtered")
        shown {
            CompositionLocalProvider(LocalRevealedFilterReason provides { candidate -> revealedFilterReason(state, candidate) }) {
                LazyColumn {
                    item { PostCard(post = post, state = state, onOpen = {}) }
                    item { PostCard(post = other, state = state, onOpen = {}) }
                }
            }
        }
        composeRule.onNodeWithText("Filtered by u/someone").assertExists()
        composeRule.onNodeWithText("Not filtered").assertExists()
        assertEquals(
            1,
            composeRule.onAllNodesWithTextCount("Filtered by"),
        )
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesWithTextCount(text: String) =
        onAllNodes(androidx.compose.ui.test.hasText(text, substring = true)).fetchSemanticsNodes().size

    /** REFINE03_A_SAVED_COPY_CAN_BE_OPENED_ON_PURPOSE_V1 */
    @Test
    fun aChosenCopySaysSoAndOffersTheLatest() {
        var latest = 0
        shown {
            androidx.compose.foundation.layout.Column {
                OfflineCopyRow(OfflineCopyShown(emptyList(), 1L, afterTheFeed = false, chosen = true)) { latest++ }
                OfflineCopyRow(OfflineCopyShown(emptyList(), 1L, afterTheFeed = false)) { latest += 10 }
            }
        }
        composeRule.onNodeWithText("Showing what is saved").assertExists()
        composeRule.onNodeWithText("No connection. Showing what is saved").assertExists()
        composeRule.onNodeWithText("Show latest").performClick()
        assertEquals("only the chosen copy has the button", 1, latest)
    }

    /** REFINE03_A_COMMUNITY_OR_CUSTOM_FEED_IS_SAVED_FROM_ITS_MENU_V1 */
    @Test
    fun saveEveryNightFromAMenuAddsTheSourceAndTurnsOfflineReadingOn() {
        val state = state()
        var closed = 0
        shown {
            androidx.compose.foundation.layout.Column {
                OfflineSourceMenuItems(
                    state = state,
                    source = OfflineSource(OfflineSourceKind.COMMUNITY, "android"),
                    onDone = { closed++ },
                )
            }
        }
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodes(androidx.compose.ui.test.hasText("Save every night"))
                .fetchSemanticsNodes().singleOrNull()
                ?.config?.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled) == false
        }
        composeRule.onNodeWithText("Save every night").performClick()
        var seen: Any? = null
        try {
            composeRule.waitUntil(10_000) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                val choices = OfflineChoicesStore(context).readOrNull(account.stableId)
                seen = choices
                choices?.let { it.enabled && it.source("r:android")?.everyNight == true } == true
            }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("stored: $seen", timeout)
        }
        assertEquals(1, closed)
    }

    /** REFINE03_SAVED_ITEMS_ARE_SELECTED_TOGETHER_V1 */
    @Test
    fun aLongPressSelectsWithoutOpeningAndATapStillOpens() {
        var selected = 0
        var opened = 0
        shown {
            Box(Modifier.selectOnLongPress { selected++ }) {
                Button(onClick = { opened++ }, modifier = Modifier.size(200.dp)) { Text("A saved row") }
            }
        }
        composeRule.onNodeWithText("A saved row").performTouchInput { longClick() }
        composeRule.waitForIdle()
        assertEquals(1, selected)
        assertEquals("a long press does not open the row", 0, opened)
        composeRule.onNodeWithText("A saved row").performClick()
        composeRule.waitForIdle()
        assertEquals(1, opened)
        assertEquals(1, selected)
    }

    /** REFINE03_SAVED_ITEMS_ARE_SELECTED_TOGETHER_V1: the folder sheet takes several items at once. */
    @Test
    fun theFolderSheetPutsEverySelectedItemInAFolder() {
        val state = state()
        val first = RedditSavedHistoryUiItem.PostItem("t3_a", post.copy(id = "a"))
        val second = RedditSavedHistoryUiItem.PostItem("t3_b", post.copy(id = "b"))
        val calls = mutableListOf<Triple<String, String, Boolean>>()
        val library = SavedLibraryEntryPoints(
            libraries = mapOf(
                account.stableId to SavedLibraryUiState(
                    entries = listOf(SavedLibraryUiEntry(first, folderIds = setOf("f")), SavedLibraryUiEntry(second)),
                    folders = listOf(SavedLibraryUiFolder("f", "Recipes")),
                ),
            ),
            onSetInFolder = { _, item, folder, on -> calls += Triple(item.fullname, folder, on) },
        )
        state.savedFolderChoiceMany = listOf(first, second)
        shown { CompositionLocalProvider(LocalSavedLibrary provides library) { SavedLibraryHost(state) } }
        composeRule.onNodeWithText("Add 2 items to folder").assertExists()
        composeRule.onNodeWithText("Recipes").performClick()
        composeRule.waitForIdle()
        assertEquals(
            "one of two is in it, so the switch is off and puts both in",
            listOf(Triple("t3_a", "f", true), Triple("t3_b", "f", true)),
            calls,
        )
    }

    /** REFINE03_THE_MODERATE_SHEET_BANS_OR_MUTES_THE_AUTHOR_V1 */
    @Test
    fun theModerateSheetOffersBanAndMuteForTheAuthor() {
        val banned = mutableListOf<String>()
        val muted = mutableListOf<String>()
        shown {
            ModeratorActionsSheet(
                target = ModeratorReportTarget("t3_one", "test"),
                onModerate = {},
                onRemove = {},
                onOpenReports = {},
                onOpenContentControls = {},
                onDismiss = {},
                author = "someone",
                onBanAuthor = { banned += it },
                onMuteAuthor = { muted += it },
            )
        }
        composeRule.onNodeWithText("Ban u/someone").performClick()
        composeRule.onNodeWithText("Mute u/someone").performClick()
        assertEquals(listOf("someone"), banned)
        assertEquals(listOf("someone"), muted)
    }

    /** REFINE03_PRIVATE_NOTES_ARE_LISTED_IN_THE_LIBRARY_V1 */
    @Test
    fun theNotesTabListsEveryNoteAndOpensItsEditor() {
        val tags = mutableMapOf(account.stableId to mapOf("alice" to UserTag(label = "Friend", note = "met at the meetup")))
        val state = state(tags)
        val edited = mutableListOf<String>()
        shown {
            LazyColumn {
                privateNoteItems(state = state, query = "", onQueryChange = {}, onEdit = { edited += it })
            }
        }
        composeRule.onNodeWithText("u/alice").assertExists()
        composeRule.onNodeWithText("met at the meetup").performClick()
        assertEquals(listOf("alice"), edited)
    }
}
