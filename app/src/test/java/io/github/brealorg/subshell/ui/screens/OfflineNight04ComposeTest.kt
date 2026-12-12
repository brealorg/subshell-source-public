package io.github.brealorg.subshell.ui.screens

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
    }

    @After
    fun tearDown() {
        cache.close()
        CachePayloadSeal.production = sealBefore
    }

    private fun show(choices: OfflineChoices = OfflineChoices(), prepare: SubshellState.() -> Unit = {}) {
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
            OfflineReadingSettingsScreen(
                state = state,
                runtime = OfflineReadingRuntime(customFeedsState = feeds, onOpenSource = { opened += it }),
                onBack = {},
                controllerOverride = OfflineReadingController(context, Dispatchers.Main.immediate, { copies }),
            )
        }
    }

    private fun content(body: @Composable () -> Unit) {
        composeRule.setContent { SubshellTheme { body() } }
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
    fun aRemovedSourceTakesItsCopyAndRemoveAllLeavesTheChoices() {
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
        assertNull(copies.copy(ACCOUNT, space.key))
        assertEquals(listOf(mars.key), stored().sources.map { it.key })

        scrollTo("Remove all now")
        composeRule.onNodeWithText("Remove all now").performClick()
        composeRule.onAllNodesWithText("Remove all now")[1].performClick()
        composeRule.waitForIdle()
        assertNull(copies.copy(ACCOUNT, mars.key))
        assertEquals("still chosen", listOf(mars.key), stored().nightly.map { it.key })
        assertNull(stored().nightly.single().savedAtEpochMillis)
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
