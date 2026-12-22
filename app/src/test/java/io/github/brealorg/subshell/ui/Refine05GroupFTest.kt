package io.github.brealorg.subshell.ui

import io.github.brealorg.subshell.data.account.CommentTargetLookup
import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.data.RedditAccountHistoryKind
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.RedditAccountHistoryUiState
import io.github.brealorg.subshell.data.account.RedditCommunityDiscoveryUiFailureKind
import io.github.brealorg.subshell.data.account.RedditCommunityDiscoveryUiState
import io.github.brealorg.subshell.data.account.RedditModeratorQueueKind
import io.github.brealorg.subshell.data.redditAccountHistoryQueryKey
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.model.ProfileCommentFixture
import io.github.brealorg.subshell.model.ThreadPlacement
import io.github.brealorg.subshell.offline.OfflineChoices
import io.github.brealorg.subshell.offline.OfflineChoicesStore
import io.github.brealorg.subshell.offline.OfflineReadingController
import io.github.brealorg.subshell.ui.components.CommunityMuteSheet
import io.github.brealorg.subshell.ui.components.MutedCommunitiesSheet
import io.github.brealorg.subshell.ui.components.RemovalPlaceholderValues
import io.github.brealorg.subshell.ui.components.banPlaceholderValues
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.screens.LiveCommunitySearchStatus
import io.github.brealorg.subshell.ui.screens.OfflineReadingRuntime
import io.github.brealorg.subshell.ui.screens.OfflineReadingSettingsScreen
import io.github.brealorg.subshell.ui.screens.UserProfileScreen
import io.github.brealorg.subshell.ui.screens.searchPostsHiddenByFilters
import io.github.brealorg.subshell.ui.screens.settingsSearchResult
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** REFINE05 F (refine map 2): rough edges where the app said nothing, or the wrong thing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Refine05GroupFTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = AccountSessionSummary(
        stableId = "reddit:me",
        username = "me_user",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )

    private fun shown(text: String) =
        composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    // F1
    @Test
    fun aProfileCommentWhosePostCannotBeReadSaysSo() {
        ensureWorkManagerInitialized(context)
        val state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        state.selectUserProfileTab("me_user", 1)
        val history = RedditAccountHistoryUiState(
            accountStableId = account.stableId,
            username = "me_user",
            kind = RedditAccountHistoryKind.COMMENTS,
            queryKey = redditAccountHistoryQueryKey(account.stableId, "me_user", RedditAccountHistoryKind.COMMENTS),
            comments = listOf(
                ProfileCommentFixture(
                    id = "t1_gone",
                    author = "me_user",
                    postId = "t3_gone",
                    age = "1h",
                    body = "A comment on a removed post",
                    score = 1,
                    placement = ThreadPlacement.TOP,
                    community = "kotlin",
                    postTitle = "Removed post",
                ),
            ),
            loaded = true,
        )
        val notices = ViewportErrorHostState()
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalViewportErrorHostState provides notices) {
                    UserProfileScreen(
                        username = "me_user",
                        state = state,
                        redditAccountHistoryState = history,
                        onResolveRedditProfileCommentTarget = { _, _, _, onResolved -> onResolved(CommentTargetLookup.NotFound) },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertNull(notices.currentRequest)

        composeRule.onAllNodesWithText("A comment on a removed post", substring = true).onFirst().performClick()
        composeRule.waitForIdle()

        val request = notices.currentRequest
        assertNotNull(request)
        assertEquals(context.getString(R.string.app_link_post_unavailable), request?.presentation?.title?.resolve(context))
    }

    // F2
    @Test
    fun communitySearchSaysSearchingFailedOrNoneFound() {
        var discovery by mutableStateOf<RedditCommunityDiscoveryUiState?>(null)
        composeRule.setContent { SubshellTheme { LiveCommunitySearchStatus(query = "zz", state = discovery) } }
        composeRule.waitForIdle()
        assertEquals(1, shown("Searching Reddit communities for “zz”"))

        discovery = RedditCommunityDiscoveryUiState(
            failureKind = RedditCommunityDiscoveryUiFailureKind.TRANSPORT,
        )
        composeRule.waitForIdle()
        assertEquals(1, shown("Couldn't load Reddit communities"))

        discovery = RedditCommunityDiscoveryUiState(loaded = true)
        composeRule.waitForIdle()
        assertEquals(1, shown("No communities found for “zz”"))
        assertEquals(0, shown("No local results"))
    }

    // F3
    @Test
    fun postsHiddenByLanguageCountAsFilteredUntilShown() {
        assertTrue(searchPostsHiddenByFilters(filteredCount = 0, languageHiddenPosts = 2, languageRevealed = false))
        assertFalse(searchPostsHiddenByFilters(filteredCount = 0, languageHiddenPosts = 2, languageRevealed = true))
        assertFalse(searchPostsHiddenByFilters(filteredCount = 0, languageHiddenPosts = 0, languageRevealed = false))
        assertTrue(searchPostsHiddenByFilters(filteredCount = 1, languageHiddenPosts = 0, languageRevealed = true))
    }

    // F4
    @Test
    fun theMuteSheetsSayADirectVisitShowsOnlyAboutWhenSoSet() {
        composeRule.setContent {
            SubshellTheme {
                CommunityMuteSheet(
                    communityLabel = "r/pics",
                    nowEpochMillis = 1_800_000_000_000L,
                    onDismiss = {},
                    onMute = {},
                    directVisitsShowPosts = false,
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, shown("A direct visit shows only the community's About"))
        assertEquals(0, shown("Direct visits"))
    }

    @Test
    fun theMutedListSaysADirectVisitShowsOnlyAboutWhenSoSet() {
        composeRule.setContent {
            SubshellTheme {
                MutedCommunitiesSheet(
                    mutes = emptyList(),
                    nowEpochMillis = 1_800_000_000_000L,
                    communityLabel = { "r/$it" },
                    onDismiss = {},
                    onChange = {},
                    onUnmute = {},
                    directVisitsShowPosts = false,
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, shown("A direct visit shows only the community's About"))
    }

    // F5
    @Test
    fun saveNowWithoutANetworkSaysItWaitsForAConnection() {
        ensureWorkManagerInitialized(context)
        OfflineChoicesStore(context).apply {
            forgetAccount(account.stableId)
            val _ = update(account.stableId) { OfflineChoices(enabled = true) }
        }
        val controller = object : OfflineReadingController(context) {
            override fun waitingForConnection(): Flow<Boolean> = flowOf(true)
        }
        val state = SubshellState(
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
        )
        composeRule.setContent {
            SubshellTheme {
                OfflineReadingSettingsScreen(
                    state = state,
                    runtime = OfflineReadingRuntime(),
                    onBack = {},
                    controllerOverride = controller,
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, shown("Waiting for a connection"))
        OfflineChoicesStore(context).forgetAccount(account.stableId)
    }

    // F6
    @Test
    fun settingsSearchFindsTopics() {
        assertTrue("content-filters" in settingsSearchResult("topics").itemKeys)
        assertTrue("content-filters" in settingsSearchResult("topic").itemKeys)
    }

    // F7
    @Test
    fun fieldsThatTakeNoPicturesLeaveKeyboardImagesToTheKeyboard() {
        val root = File("src/main/java/io/github/brealorg/subshell/ui")
        listOf(
            "screens/CommentEditScreen.kt",
            "screens/PostEditScreen.kt",
            "components/RemovalResponseSection.kt",
            "components/InboxModmail.kt",
        ).forEach { path ->
            val source = File(root, path).readText()
            assertFalse(path, source.contains("onMediaReceived = {}"))
            assertTrue(path, source.contains("onMediaReceived = null"))
        }
    }

    // F8
    @Test
    fun aBanFromAPostFillsThePostsPlaceholdersForThatAuthorOnly() {
        val post = RemovalPlaceholderValues(
            author = "spammer",
            kind = RedditModeratorQueueKind.POST,
            community = "pics",
            postTitle = "Buy now",
            link = "https://www.reddit.com/comments/abc/",
        )
        val same = banPlaceholderValues(post, "spammer", "spammer", "pics")
        assertEquals("Buy now", same.postTitle)
        assertEquals("https://www.reddit.com/comments/abc/", same.link)
        assertEquals(RedditModeratorQueueKind.POST, same.kind)
        assertEquals("spammer", same.author)

        val other = banPlaceholderValues(post, "spammer", "someone_else", "pics")
        assertNull(other.postTitle)
        assertNull(other.link)
        assertEquals("someone_else", other.author)
        assertEquals("pics", other.community)

        val fromList = banPlaceholderValues(null, "", "someone", "pics")
        assertEquals(RemovalPlaceholderValues(author = "someone", community = "pics"), fromList)
    }
}
