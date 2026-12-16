package io.github.brealorg.subshell.ui.screens

import io.github.brealorg.subshell.offline.mainFeedOfflineSource
import io.github.brealorg.subshell.data.RedditMainFeed
import io.github.brealorg.subshell.ui.s
import org.junit.Assert.assertNotNull
import kotlinx.coroutines.runBlocking
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import androidx.compose.runtime.CompositionLocalProvider
import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.CustomFeedSummary
import io.github.brealorg.subshell.data.account.CustomFeedsUiState
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.cache.RoomSubshellCacheStore
import io.github.brealorg.subshell.data.cache.SoftwareAesCipher
import io.github.brealorg.subshell.data.cache.SubshellCacheDatabase
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.offline.OfflineChoices
import io.github.brealorg.subshell.offline.OfflineChoicesStore
import io.github.brealorg.subshell.offline.OfflineCopies
import io.github.brealorg.subshell.offline.OfflineCopyShown
import io.github.brealorg.subshell.offline.OfflineImageStore
import io.github.brealorg.subshell.offline.OfflineKeep
import io.github.brealorg.subshell.offline.OfflineProblem
import io.github.brealorg.subshell.offline.OfflineReadingController
import io.github.brealorg.subshell.offline.OfflineSource
import io.github.brealorg.subshell.offline.OfflineWait
import io.github.brealorg.subshell.offline.communityOfflineSource
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.components.OfflineCopyRow
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import io.github.brealorg.subshell.offline.OfflineRemovalTimers
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** OFFLINENIGHT04_WHAT_IS_SAVED_IS_ONE_PAGE_V1: Settings › Offline reading, and the row over a copy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class OfflineNight04ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val sealBefore = CachePayloadSeal.production
    private lateinit var store: OfflineChoicesStore
    private lateinit var cache: RoomSubshellCacheStore
    private lateinit var copies: OfflineCopies
    private val opened = mutableListOf<OfflineSource>()
    private val notices = ViewportErrorHostState()
    private lateinit var controller: OfflineReadingController

    private val account = AccountSessionSummary(
        stableId = ACCOUNT,
        username = "me",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )

    @Before
    fun setUp() {
        CachePayloadSeal.production = { CipherCachePayloadSeal(SoftwareAesCipher(keyByte = 1)) }
        ensureWorkManagerInitialized(context)
        store = OfflineChoicesStore(context)
        store.forgetAccount(ACCOUNT)
        cache = RoomSubshellCacheStore(
            Room.inMemoryDatabaseBuilder(context, SubshellCacheDatabase::class.java).allowMainThreadQueries().build(),
        )
        copies = OfflineCopies(cache, OfflineImageStore(Files.createTempDirectory("offline-page").toFile()), imageTargetWidthPx = 0)
        controller = OfflineReadingController(context, Dispatchers.Main.immediate, { copies })
    }

    @After
    fun tearDown() {
        cache.close()
        CachePayloadSeal.production = sealBefore
    }

    private fun show(
        choices: OfflineChoices = OfflineChoices(),
        page: androidx.compose.runtime.State<Boolean> = androidx.compose.runtime.mutableStateOf(true),
        prepare: SubshellState.() -> Unit = {},
    ) {
        val _ = store.update(ACCOUNT) { choices }
        val state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = ACCOUNT,
            initialInteractionSideConfigured = true,
        ).apply(prepare)
        val feeds = CustomFeedsUiState(
            accountStableId = ACCOUNT,
            feeds = listOf(CustomFeedSummary("/user/me/m/tech/", "Tech", "", "private", emptyList())),
        )
        content {
            if (page.value) OfflineReadingSettingsScreen(
                state = state,
                runtime = OfflineReadingRuntime(customFeedsState = feeds, onOpenSource = { opened += it }),
                onBack = {},
                controllerOverride = controller,
            )
        }
    }

    private fun content(body: @Composable () -> Unit) {
        composeRule.setContent { SubshellTheme { CompositionLocalProvider(LocalViewportErrorHostState provides notices) { body() } } }
        composeRule.waitForIdle()
    }

    private fun scrollTo(text: String) = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text, substring = true))
    private fun stored() = requireNotNull(store.readOrNull(ACCOUNT))

    @Test
    fun itIsOffUntilTurnedOnAndThenAsksWhatToSave() {
        show()
        composeRule.onNode(isToggleable() and hasText("Save every night", substring = true)).assertIsOff().performClick()
        composeRule.waitForIdle()

        // The list of feeds opens, since there is nothing to save yet.
        composeRule.onNode(isToggleable() and hasText("Popular")).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isToggleable() and hasText("Tech")).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isToggleable() and hasText("Tech")).assertIsOn()

        assertEquals(true, stored().enabled)
        assertEquals(listOf("feed:popular", "m:user/me/m/tech"), stored().nightly.map { it.key })
    }

    @Test
    fun aSourceSaysWhenItWasSavedOrWhyNotAndOpensItsFeed() {
        show(
            OfflineChoices(
                enabled = true,
                waitingFor = setOf(OfflineWait.WIFI),
                sources = listOf(
                    communityOfflineSource("space").copy(savedAtEpochMillis = System.currentTimeMillis(), savedPosts = 25),
                    communityOfflineSource("closed").copy(problem = OfflineProblem.NOT_AVAILABLE),
                    communityOfflineSource("new"),
                ),
            ),
        )
        scrollTo("no Wi-Fi")
        composeRule.onNodeWithText("Not saved last night: no Wi-Fi", substring = true).assertIsDisplayed()
        scrollTo("· 25 posts")
        composeRule.onNodeWithText("Reddit does not show it to this account", substring = true).assertExists()
        composeRule.onNodeWithText("25 posts, not saved yet").assertExists()

        composeRule.onNode(hasText("r/space") and hasClickAction()).performClick()
        assertEquals(listOf("r:space"), opened.map { it.key })
    }

    @Test
    fun aHiddenCommunityIsNotNamedOrOpened() {
        show(
            OfflineChoices(enabled = true, sources = listOf(communityOfflineSource("secretplace"))),
            prepare = { toggleHiddenCommunity("secretplace") },
        )
        scrollTo("Hidden community")
        composeRule.onNodeWithText("Hidden community").assertExists()
        assertEquals(0, composeRule.onAllNodesWithText("secretplace", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodes(hasText("Hidden community") and hasClickAction()).fetchSemanticsNodes().size)
    }

    @Test
    fun aRemovedSourceTakesItsCopyAfterUndosTimeAndRemoveAllLeavesTheChoices() {
        val space = communityOfflineSource("space")
        val mars = communityOfflineSource("mars")
        listOf(space, mars).forEach {
            copies.save(ACCOUNT, it.key, listOf(SampleData.posts.first().copy(id = "t3_${it.id}", community = "r/${it.id}")), 5_000L, OfflineKeep.MONTH)
        }
        show(OfflineChoices(enabled = true, sources = listOf(space, mars).map { it.copy(savedAtEpochMillis = 5_000L, savedPosts = 1) }))

        scrollTo("r/space")
        composeRule.onNode(hasContentDescription("Options for r/space")).performClick()
        composeRule.onNodeWithText("Remove").performClick()
        composeRule.waitForIdle()
        // REFINE01_A_REMOVED_SOURCE_CAN_BE_PUT_BACK_V1: off the list at once, the copy kept for Undo.
        assertEquals(listOf(mars.key), stored().sources.map { it.key })
        assertNotNull(copies.copy(ACCOUNT, space.key))
        assertEquals("Removed from offline reading", notices.currentRequest?.presentation?.title?.s)
        assertEquals("r/space", notices.currentRequest?.presentation?.message?.s)
        runBlocking { controller.forgetCopy(ACCOUNT, space.key) }
        assertNull(copies.copy(ACCOUNT, space.key))

        scrollTo("Remove all now")
        composeRule.onNodeWithText("Remove all now").performClick()
        composeRule.onAllNodesWithText("Remove all now")[1].performClick()
        composeRule.waitForIdle()
        assertNull(copies.copy(ACCOUNT, mars.key))
        assertEquals("still chosen", listOf(mars.key), stored().nightly.map { it.key })
        assertNull(stored().nightly.single().savedAtEpochMillis)
    }

    @Test
    fun undoPutsARemovedSourceBackWithItsCopy() {
        val space = communityOfflineSource("space").copy(savedAtEpochMillis = 5_000L, savedPosts = 1, postCount = 50)
        copies.save(ACCOUNT, space.key, listOf(SampleData.posts.first().copy(id = "t3_space", community = "r/space")), 5_000L, OfflineKeep.MONTH)
        show(OfflineChoices(enabled = true, sources = listOf(space)))

        scrollTo("r/space")
        composeRule.onNode(hasContentDescription("Options for r/space")).performClick()
        composeRule.onNodeWithText("Remove").performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), stored().sources.map { it.key })

        composeRule.runOnIdle { notices.retryCurrent() }
        awaitSourcesPutBack()
        assertEquals(listOf(space), stored().sources)
        runBlocking { controller.forgetCopy(ACCOUNT, space.key) }
        assertNotNull("put back, so its copy stays", copies.copy(ACCOUNT, space.key))
    }

    /** OFFLINEREVIEW02_UNDO_OUTLIVES_THE_PAGE_V1 */
    @Test
    fun undoAfterThePageIsLeftStillPutsTheSourceBack() {
        val space = communityOfflineSource("space").copy(savedAtEpochMillis = 5_000L, savedPosts = 1, postCount = 50)
        val page = androidx.compose.runtime.mutableStateOf(true)
        show(OfflineChoices(enabled = true, sources = listOf(space)), page)

        scrollTo("r/space")
        composeRule.onNode(hasContentDescription("Options for r/space")).performClick()
        composeRule.onNodeWithText("Remove").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle { page.value = false }
        composeRule.waitForIdle()

        composeRule.runOnIdle { notices.retryCurrent() }
        awaitSourcesPutBack()
        assertEquals(listOf(space), stored().sources)
    }

    /**
     * Undo puts a source back on removalScope (Dispatchers.IO, OFFLINEREVIEW02_UNDO_OUTLIVES_THE_PAGE_V1),
     * which waitForIdle does not wait for.
     */
    private fun awaitSourcesPutBack() {
        val until = System.currentTimeMillis() + 5_000L
        while (stored().sources.isEmpty() && System.currentTimeMillis() < until) {
            Thread.sleep(20)
            composeRule.waitForIdle()
        }
    }

    /** OFFLINEREVIEW02_ONLY_THE_LAST_REMOVALS_TIMER_FORGETS_V1 */
    @Test
    fun onlyTheNewestRemovalsTimerMayForgetTheCopy() {
        val first = OfflineRemovalTimers.start(ACCOUNT, "community:space")
        OfflineRemovalTimers.cancel(ACCOUNT, "community:space")
        val second = OfflineRemovalTimers.start(ACCOUNT, "community:space")
        assertFalse("the first removal was undone", OfflineRemovalTimers.finish(ACCOUNT, "community:space", first))
        assertTrue(OfflineRemovalTimers.finish(ACCOUNT, "community:space", second))
        val put = OfflineRemovalTimers.start(ACCOUNT, "community:mars")
        OfflineRemovalTimers.cancel(ACCOUNT, "community:mars")
        assertFalse("put back", OfflineRemovalTimers.finish(ACCOUNT, "community:mars", put))
    }

    @Test
    fun whatIsUntickedInTheFeedSheetIsNamedWithUndoWhenTheSheetCloses() {
        val popular = mainFeedOfflineSource(RedditMainFeed.POPULAR).copy(savedAtEpochMillis = 5_000L, savedPosts = 1)
        copies.save(ACCOUNT, popular.key, listOf(SampleData.posts.first().copy(id = "t3_pop")), 5_000L, OfflineKeep.MONTH)
        show(OfflineChoices(enabled = true, sources = listOf(popular)))

        composeRule.onNodeWithText("Choose feeds").performClick()
        composeRule.waitForIdle()
        composeRule.onNode(isToggleable() and hasText("Popular")).performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<String>(), stored().sources.map { it.key })
        assertNull("a notice under the sheet would not be seen", notices.currentRequest)

        composeRule.onNode(isToggleable() and hasText("Popular")).performClick()
        composeRule.waitForIdle()
        assertEquals("ticked again: back as it was", listOf(popular), stored().sources)
        composeRule.onNode(isToggleable() and hasText("Popular")).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Close sheet").performClick()
        composeRule.waitForIdle()
        assertEquals("Removed from offline reading", notices.currentRequest?.presentation?.title?.s)
        assertEquals("Popular", notices.currentRequest?.presentation?.message?.s)
        composeRule.runOnIdle { notices.retryCurrent() }
        awaitSourcesPutBack()
        assertEquals(listOf(popular), stored().sources)
        runBlocking { controller.forgetCopy(ACCOUNT, popular.key) }
        assertNotNull(copies.copy(ACCOUNT, popular.key))
    }

    @Test
    fun howManyPostsAndHowLongAreTheReadersChoice() {
        show(OfflineChoices(sources = listOf(communityOfflineSource("space"))))
        composeRule.onNode(hasText("Keep for") and hasClickAction()).performClick()
        composeRule.onNodeWithText("3 days").performClick()
        composeRule.waitForIdle()
        assertEquals(OfflineKeep.THREE_DAYS, stored().keep)

        scrollTo("r/space")
        composeRule.onNodeWithContentDescription("Options for r/space").performClick()
        composeRule.onNodeWithText("50 posts").performClick()
        composeRule.waitForIdle()
        assertEquals(50, stored().sources.single().postCount)
    }

    @Test
    fun theRowOverACopySaysSoAndItsTime() {
        content { OfflineCopyRow(OfflineCopyShown(emptyList(), System.currentTimeMillis(), afterTheFeed = false)) }
        composeRule.onNodeWithText("No connection. Showing what is saved").assertIsDisplayed()
        composeRule.onNodeWithText("Saved today", substring = true).assertIsDisplayed()
    }

    private companion object {
        const val ACCOUNT = "reddit:offline-page"
    }
}
