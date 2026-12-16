package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.auth.SavedLibraryController
import io.github.brealorg.subshell.backup.PortableSavedItem
import io.github.brealorg.subshell.backup.PortableSavedLibrary
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.PostSavePhase
import io.github.brealorg.subshell.data.account.PostSaveUiState
import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiState
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.redditMixedSavedHistoryQueryKey
import io.github.brealorg.subshell.data.savedlibrary.SavedLibraryDatabase
import io.github.brealorg.subshell.data.savedlibrary.SavedLibraryStore
import io.github.brealorg.subshell.data.savedlibrary.savedComment
import io.github.brealorg.subshell.data.savedlibrary.savedPost
import io.github.brealorg.subshell.data.savedlibrary.withWholeList
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.ui.LocalSavedLibrary
import io.github.brealorg.subshell.ui.SavedLibraryEntryPoints
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.components.SavedLibraryHost
import io.github.brealorg.subshell.ui.components.cleanSavedFolderName
import io.github.brealorg.subshell.ui.components.savedFolderNameTaken
import io.github.brealorg.subshell.ui.components.ViewportErrorTrayHost
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SAVEDLIBRARY01_SAVED_IS_SEARCHED_AND_FILED_V1: the Saved page as the reader uses it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h2400dp")
class SavedLibrary01ComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val account = AccountSessionSummary(
        stableId = "reddit:me",
        username = "reader",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )
    private val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        SavedLibraryDatabase::class.java,
    ).allowMainThreadQueries().build()
    private val store = SavedLibraryStore({ database }, CachePayloadSeal.Plain, Dispatchers.Unconfined)
    private val job = Job()
    private val controller = SavedLibraryController(
        CoroutineScope(Dispatchers.Unconfined + job), store, mapDispatcher = Dispatchers.Unconfined, newFolderId = { "f" },
    )
    private val state = SubshellState(
        initialAccountSessions = listOf(account),
        initialActiveAccountId = account.stableId,
        initialInteractionSideConfigured = true,
    )

    private var refreshes = 0
    private val onScreen = mutableStateOf(true)

    @After
    fun close() {
        job.cancel()
        database.close()
    }

    private fun show() {
        runBlocking {
            store.change(account.stableId) {
                it.withWholeList(
                    listOf(savedPost("ramen", title = "Weeknight ramen"), savedComment("c1", "Boil them", "Noodle thread"), savedPost("moon", title = "Moon map")),
                    1L,
                )
            }
        }
        state.setAuthenticatedPostSaveRequester { request ->
            runBlocking { controller.onSaveStarted(request) }
            controller.onSaveSettled(request)
            state.synchronizePostSaveState(
                PostSaveUiState(PostSavePhase.SUCCEEDED, request.accountStableId, request.postFullname, request.saved),
            )
        }
        state.selectUserProfileTab(account.username, 2) // Saved
        val context = ApplicationProvider.getApplicationContext<Application>()
        ensureWorkManagerInitialized(context)
        val coordinator = testVideoPlaybackCoordinator(context)
        val notices = ViewportErrorHostState()
        composeRule.setContent {
            val libraries by controller.uiState.collectAsState()
            val change by controller.change.collectAsState()
            SubshellTheme {
                CompositionLocalProvider(
                    LocalVideoPlaybackCoordinator provides coordinator,
                    LocalViewportErrorHostState provides notices,
                    LocalSavedLibrary provides SavedLibraryEntryPoints(
                        libraries = libraries,
                        change = change,
                        onChangeShown = controller::changeShown,
                        onLoad = controller::load,
                        onItemSeen = controller::noteItem,
                        onCreateFolder = controller::createFolder,
                        onRenameFolder = controller::renameFolder,
                        onDeleteFolder = controller::deleteFolder,
                        onSetInFolder = controller::setInFolder,
                    ),
                ) {
                    SavedLibraryHost(state)
                    Column {
                        Box(Modifier.weight(1f)) {
                            if (onScreen.value) UserProfileScreen(
                                username = account.username,
                                state = state,
                                redditSavedHistoryState = RedditSavedHistoryUiState(
                                    accountStableId = account.stableId,
                                    username = account.username,
                                    queryKey = redditMixedSavedHistoryQueryKey(account.stableId, account.username),
                                    loaded = true,
                                ),
                                onRefreshRedditSavedHistory = { _, _ -> refreshes += 1 },
                            )
                        }
                        ViewportErrorTrayHost(notices)
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun tap(text: String) {
        composeRule.onAllNodes(hasText(text) and hasClickAction()).onFirst().performClick()
        composeRule.waitForIdle()
    }

    private fun count(text: String) = composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    /** A dialog with a text field never goes idle under Robolectric (HANDOVER-HISTORY 2026-10-10). */
    private fun makeFolder(name: String) {
        composeRule.runOnIdle { controller.createFolder(account.stableId, name) {} }
        composeRule.waitForIdle()
    }

    @Test
    fun searchAndChipsNarrowWhatIsShown() {
        show()
        composeRule.onNodeWithText("Search 3 saved items").assertIsDisplayed().performTextReplacement("ramen week")
        composeRule.waitForIdle()
        assertEquals(1, count("Weeknight ramen"))
        assertEquals(0, count("Moon map"))
        composeRule.onNode(hasSetTextAction()).performTextReplacement("zzz")
        composeRule.onNodeWithText("Nothing found").assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("")
        composeRule.onAllNodes(hasText("Comments") and hasClickAction()).let { chips ->
            chips[chips.fetchSemanticsNodes().lastIndex].performClick()
        }
        composeRule.waitForIdle()
        assertEquals(1, count("Noodle thread"))
        assertEquals(0, count("Moon map"))
    }

    // SAVEDLIBRARY03_NEW_FOLDER_IS_NEVER_CUT_AT_THE_EDGE_V1
    @Test
    fun withNoFolderNewFolderComesFirstAndIsWhole() {
        show()
        val root = composeRule.onRoot().getBoundsInRoot()
        val newFolder = composeRule.onNode(hasText("New folder") and hasClickAction()).getBoundsInRoot()
        val community = composeRule.onNode(hasText("Community") and hasClickAction()).getBoundsInRoot()
        assertTrue("New folder ends at ${newFolder.right}, the screen at ${root.right}", newFolder.right <= root.right)
        assertTrue("New folder comes before the other chips of its line", newFolder.left < community.left)
    }

    // SAVEDLIBRARY01_THE_SEARCH_FIELD_STAYS_ABOVE_THE_KEYBOARD_V1
    @Test
    fun theSearchFieldIsAtTheTopWhileTheReaderTypesAlsoWithNoResult() {
        show()
        val before = composeRule.onNode(hasSetTextAction()).getBoundsInRoot().top
        composeRule.onNode(hasSetTextAction()).performClick()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("zzz")
        composeRule.waitForIdle()
        val typing = composeRule.onNode(hasSetTextAction()).getBoundsInRoot().top
        assertTrue("$before -> $typing", before > 200.dp && typing < 160.dp)
        // A filter is not typing: the keyboard and the room under the list go.
        composeRule.onAllNodes(hasText("Posts") and hasClickAction()).let { it[it.fetchSemanticsNodes().lastIndex].performClick() }
        composeRule.waitForIdle()
        composeRule.onNode(hasSetTextAction()).assertIsNotFocused()
    }

    @Test
    fun aSavedCommentGoesInAFolderAndUndoPutsItBackThere() {
        show()
        makeFolder("Recipes")
        composeRule.onNodeWithContentDescription("Comment options").performClick()
        tap("Add to folder")
        composeRule.onNode(isToggleable() and hasText("Recipes")).assertIsOff().performClick()
        composeRule.onNode(isToggleable() and hasText("Recipes")).assertIsOn()
        composeRule.runOnIdle { state.savedFolderChoice = null }
        composeRule.waitForIdle()
        assertEquals(setOf("f"), runBlocking { store.load(account.stableId) }.entry("t1_c1")!!.folderIds)

        composeRule.onNodeWithContentDescription("Comment options").performClick()
        tap("Unsave comment")
        assertEquals(0, count("Noodle thread"))
        composeRule.onNodeWithText("Removed from Saved").assertIsDisplayed()
        tap("Undo")
        assertEquals(1, count("Noodle thread"))
        assertEquals(setOf("f"), runBlocking { store.load(account.stableId) }.entry("t1_c1")!!.folderIds)
    }

    @Test
    fun anEmptyFolderSaysWhatToDoAndDeletingItUnsavesNothing() {
        show()
        makeFolder("Dinner")
        tap("Dinner")
        composeRule.onNodeWithText("This folder is empty").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Folder options").performClick()
        tap("Delete")
        composeRule.onNodeWithText("Delete “Dinner”?").assertIsDisplayed()
        tap("Delete")
        assertEquals(0, count("Dinner"))
        assertEquals(1, count("Moon map"))
        assertEquals(3, runBlocking { store.load(account.stableId) }.entries.size)
    }

    // SAVEDLIBRARY02_A_RESTORED_LIBRARY_IS_READ_AGAIN_V1
    @Test
    fun comingBackToSavedAfterARestoreReadsRedditsListAgain() {
        show()
        fun leaveAndReturn(meanwhile: () -> Unit) {
            composeRule.runOnIdle { onScreen.value = false }
            composeRule.waitForIdle()
            meanwhile()
            composeRule.runOnIdle { onScreen.value = true }
            composeRule.waitForIdle()
        }
        assertEquals(1, refreshes)
        leaveAndReturn {}
        assertEquals(1, refreshes)
        leaveAndReturn {
            val backup = PortableSavedLibrary(
                items = listOf(PortableSavedItem("t3_old", "Old soup", "soup", "cook", "/r/soup/comments/old/old_soup/")),
            )
            runBlocking { controller.restoreBackup(mapOf(account.stableId to backup)) {} }
        }
        assertEquals(1, count("Old soup"))
        assertEquals(1, count("From a backup: title and link only"))
        assertEquals(2, refreshes)
    }

    /** SAVEDSELECTION01_THE_TOP_BAR_STAYS_WHILE_ITEMS_ARE_SELECTED_V1 */
    @Test
    fun aSelectionKeepsTheTopBarUntilItEndsOrTheScreenGoes() {
        show()
        fun select() {
            composeRule.onNodeWithText("Weeknight ramen").performTouchInput { down(center); advanceEventTime(1_000); up() }
            composeRule.waitForIdle()
        }
        select()
        assertTrue("a long press selects and holds the top bar", state.savedSelectionActive)
        composeRule.onNodeWithContentDescription("Close").performClick()
        composeRule.waitForIdle()
        assertFalse("closing the selection lets the bar go", state.savedSelectionActive)
        select()
        state.chromeVisible = false
        onScreen.value = false
        composeRule.waitForIdle()
        assertFalse("leaving Saved lets the bar go", state.savedSelectionActive)
        assertTrue("and leaves it shown, not slid away", state.chromeVisible)
    }

    @Test
    fun twoFoldersCannotHaveTheSameName() {
        assertEquals("Read later", cleanSavedFolderName("  Read   later "))
        assertTrue(savedFolderNameTaken(" recipes ", listOf("Recipes")))
        assertFalse(savedFolderNameTaken("Recipes 2", listOf("Recipes")))
    }
}
