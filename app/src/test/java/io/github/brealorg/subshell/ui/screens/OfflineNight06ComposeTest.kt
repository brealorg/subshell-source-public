package io.github.brealorg.subshell.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.CustomFeedFailureKind
import io.github.brealorg.subshell.data.account.CustomFeedPostsUiState
import io.github.brealorg.subshell.data.account.CustomFeedSummary
import io.github.brealorg.subshell.data.account.CustomFeedsUiState
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.cache.SoftwareAesCipher
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.offline.OfflineChoices
import io.github.brealorg.subshell.offline.OfflineChoicesStore
import io.github.brealorg.subshell.offline.OfflineSource
import io.github.brealorg.subshell.offline.OfflineSourceKind
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * OFFLINENIGHT06_A_SAVED_CUSTOM_FEED_OPENS_WITHOUT_ITS_LIST_V1: started without a connection, the list
 * of custom feeds cannot be read; the ones with a copy are listed from the choices and open.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class OfflineNight06ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val loads = mutableListOf<String>()
    private val sealBefore = CachePayloadSeal.production

    @Before
    fun setUp() {
        CachePayloadSeal.production = { CipherCachePayloadSeal(SoftwareAesCipher(keyByte = 1)) }
        val store = OfflineChoicesStore(context)
        store.forgetAccount(ACCOUNT)
        val _ = store.update(ACCOUNT) {
            OfflineChoices(
                enabled = true,
                sources = listOf(
                    OfflineSource(OfflineSourceKind.CUSTOM_FEED, TECH_PATH, label = "Tech", savedAtEpochMillis = 1_765_400_000_000L),
                    OfflineSource(OfflineSourceKind.CUSTOM_FEED, "/user/me/m/never/", label = "Never saved"),
                    OfflineSource(OfflineSourceKind.COMMUNITY, "android", savedAtEpochMillis = 1_765_400_000_000L),
                ),
            )
        }
    }

    @After
    fun tearDown() {
        CachePayloadSeal.production = sealBefore
    }

    private fun show(feeds: CustomFeedsUiState) {
        val coordinator = testVideoPlaybackCoordinator(context)
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalVideoPlaybackCoordinator provides coordinator) {
                    CustomFeedsContent(
                        modifier = Modifier,
                        state = SubshellState(),
                        authenticated = true,
                        accountStableId = ACCOUNT,
                        communities = emptyList(),
                        customFeedsState = feeds,
                        customFeedPostsState = CustomFeedPostsUiState(),
                        contentPadding = PaddingValues(),
                        onRefresh = {},
                        onLoadCustomFeedPosts = { _, path, _ -> loads += path },
                        onAppendCustomFeedPosts = { _, _ -> },
                        onCreateCustomFeed = {},
                        onUpdateCustomFeed = {},
                        onDeleteCustomFeed = {},
                        onResetCustomFeedCreate = {},
                        onResetCustomFeedManage = {},
                        createRequested = false,
                        onCreateRequestConsumed = {},
                        onCustomFeedFabVisibilityChanged = {},
                    )
                }
            }
        }
        composeRule.waitUntil(5_000) { shown("Saved for offline") || shown("Tech") }
        composeRule.waitForIdle()
    }

    private fun shown(text: String) =
        composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aSavedCustomFeedIsListedAndOpensWhenTheListCannotBeRead() {
        show(CustomFeedsUiState(accountStableId = ACCOUNT, failureKind = CustomFeedFailureKind.TRANSPORT))

        assertTrue(shown("Couldn’t load custom feeds"))
        assertTrue(shown("Saved for offline"))
        assertTrue("a feed never saved has no copy to open", !shown("Never saved"))
        assertTrue("a community is not a custom feed", !shown("android"))

        composeRule.onNodeWithText("Tech").performClick()
        composeRule.waitForIdle()

        assertEquals(TECH_PATH, loads.lastOrNull())
        assertTrue("the feed's members are not known from its copy", !shown("0 communities"))
    }

    @Test
    fun aListReadFromRedditHasNoSavedSection() {
        show(
            CustomFeedsUiState(
                accountStableId = ACCOUNT,
                feeds = listOf(CustomFeedSummary(TECH_PATH, "Tech", "", "private", listOf("android"))),
                contentRevision = 1L,
            ),
        )

        assertTrue(shown("Tech"))
        assertTrue(!shown("Saved for offline"))
    }

    private companion object {
        const val ACCOUNT = "reddit:offline-feeds"
        const val TECH_PATH = "/user/me/m/tech/"
    }
}
