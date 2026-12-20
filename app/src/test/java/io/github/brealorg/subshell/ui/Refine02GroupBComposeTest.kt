package io.github.brealorg.subshell.ui

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.communityposts.FollowedPost
import io.github.brealorg.subshell.communityposts.FollowedPostStop
import io.github.brealorg.subshell.communityposts.FollowedPostStore
import io.github.brealorg.subshell.data.FakeSubshellRepository
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.RedditCommunityDiscoveryUiState
import io.github.brealorg.subshell.data.account.RedditModeratorQueueItem
import io.github.brealorg.subshell.data.account.RedditModeratorQueueKind
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.model.GalleryItem
import io.github.brealorg.subshell.model.MediaFormat
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.components.ModeratorQueueItemSummary
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.screens.CommunityScreen
import io.github.brealorg.subshell.ui.screens.MediaViewerScreen
import io.github.brealorg.subshell.ui.screens.NotificationTypesSettingsScreen
import io.github.brealorg.subshell.ui.screens.SearchScreen
import io.github.brealorg.subshell.ui.screens.followedPostItems
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** REFINE02 group B, what the reader sees and taps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Refine02GroupBComposeTest {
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
    private val account = AccountSessionSummary("reddit:b", "reader", AccountSessionSource.AUTHENTICATED, AccountSessionState.CONNECTED, "Reddit")

    private fun count(text: String) = composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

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

    /** REFINE02_EVERY_RECENTS_SECTION_HAS_THE_SAME_ACTIONS_V1 */
    @Test
    fun aRecentSearchAndARecentPersonCanBeRemovedAndPutBack() {
        val history = mutableMapOf(account.stableId to listOf("cats", "dogs"))
        val index = mutableMapOf(account.stableId to listOf(SearchIndexEntry(SearchIndexKind.USER, "spez", "spez", lastSelectedEpochMs = 1L)))
        val state = SubshellState(
            repository = FakeSubshellRepository(),
            initialAccountSessions = listOf(account),
            initialActiveAccountId = account.stableId,
            initialInteractionSideConfigured = true,
            loadSearchHistory = { history[it].orEmpty() },
            persistSearchHistory = { id, list -> history[id] = list },
            loadSearchIndex = { index[it].orEmpty() },
            persistSearchIndex = { id, list -> index[id] = list },
        ).apply { openSearch(refocus = false) }
        shown {
            SearchScreen(
                state = state,
                redditCommunityDiscoveryState = RedditCommunityDiscoveryUiState(),
                onLoadRedditCommunityDiscovery = { _, _, _, _, _ -> },
                onRefreshRedditSearch = { _, _, _, _ -> },
                onBack = {},
            )
        }

        composeRule.onNodeWithContentDescription("Remove cats from recents").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("dogs"), state.recentSearches.toList())
        assertEquals("Removed from recents", notices.currentRequest?.presentation?.title?.s)
        assertEquals("cats", notices.currentRequest?.presentation?.message?.s)
        composeRule.runOnIdle { notices.retryCurrent() }
        composeRule.waitForIdle()
        assertEquals(listOf("cats", "dogs"), state.recentSearches.toList())

        composeRule.onNodeWithContentDescription("Remove u/spez from recents").performClick()
        composeRule.waitForIdle()
        assertTrue(state.searchIndexEntries.isEmpty())
        composeRule.runOnIdle { notices.retryCurrent() }
        composeRule.waitForIdle()
        assertEquals(listOf("spez"), state.searchIndexEntries.map { it.key })
    }

    /** REFINE02_A_STOPPED_POST_CAN_BE_FOLLOWED_AGAIN_V1 */
    @Test
    fun aQuietFollowedPostOffersFollowAgain() {
        val post = FollowedPost("quiet1", title = "A quiet thread", followedAtEpochMillis = 1L, stopped = FollowedPostStop.QUIET)
        val store = FollowedPostStore(context)
        store.follow(account.stableId, post)
        val state = SubshellState(initialAccountSessions = listOf(account), initialActiveAccountId = account.stableId)
        state.noteFollowedPosts(account.stableId, listOf(post))
        shown { LazyColumn { followedPostItems(state) } }

        composeRule.onNodeWithContentDescription("Options for A quiet thread").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Follow again").performClick()
        composeRule.waitUntil(5_000) { store.posts(account.stableId).single().stopped == null }
        assertNull(store.posts(account.stableId).single().commentCount)
    }

    /** REFINE02_ANDROID_TURNED_OFF_NOTIFICATIONS_IS_SAID_V1 */
    @Test
    fun theNotificationTypesPageSaysAndroidTurnedThemOff() {
        // The permission is given, so only Android's own switch is off.
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(manager).setNotificationsEnabled(false)
        val state = SubshellState(initialAccountSessions = listOf(account), initialActiveAccountId = account.stableId)
        shown { NotificationTypesSettingsScreen(state = state, onBack = {}) }

        assertEquals(1, count("Android has turned off notifications for Subshell"))
        assertEquals(1, count("Open settings"))
        shadowOf(manager).setNotificationsEnabled(true)
    }

    /** REFINE02_THE_PRIVATE_NOTE_SHOWS_IN_THE_MOD_QUEUE_V1 */
    @Test
    fun aModQueueCardShowsTheReadersTagOnTheAuthor() {
        val item = RedditModeratorQueueItem(
            fullname = "t3_q1",
            kind = RedditModeratorQueueKind.entries.first(),
            communityName = "subshell",
            author = "trouble",
            summary = "A reported post",
        )
        shown {
            ModeratorQueueItemSummary(item = item, inProgress = false, authorTag = UserTag(label = "spammer", note = "", color = UserTagColor.entries.first()))
        }
        assertEquals(1, count("spammer"))
    }

    /** REFINE02_HIDE_READ_POSTS_IS_ONE_RULE_V1 */
    @Test
    fun hideReadPostsHidesThemInACommunityToo() {
        val state = SubshellState()
        val (community, posts) = state.posts.groupBy { it.community.removePrefix("r/") }.entries.first { it.value.size >= 2 }
        posts.forEach { state.markPostRead(it.id) }
        state.updateHideReadPosts(true)
        shown {
            CommunityScreen(
                communityName = community,
                state = state,
                onRefreshRedditFeed = { _, _, _, _ -> },
                onAppendRedditFeed = { _, _, _, _ -> },
                onBack = {},
            )
        }
        assertEquals(1, count("All posts are read"))
        assertEquals(0, count(posts.first().title))
    }

    /** REFINE02_THE_GALLERY_VIEWER_DOWNLOADS_ALL_V1 */
    @Test
    fun theGalleryViewerOffersDownloadAll() {
        val gallery = Post(
            id = "t3_gal",
            community = "r/pics",
            author = "someone",
            age = "1h",
            title = "Three pictures",
            score = 1,
            comments = 0,
            kind = PostKind.GALLERY,
            gallery = (1..3).map { GalleryItem(id = "g$it", label = "Picture $it", format = MediaFormat.IMAGE, remoteImageUri = "https://i.redd.it/g$it.jpg") },
        )
        val state = SubshellState()
        shown { MediaViewerScreen(post = gallery, state = state, onBack = {}) }
        // VIEWER01: one Download button; the gallery's menu offers this picture or all.
        composeRule.onNodeWithText("Download").performClick()
        assertEquals(1, composeRule.onAllNodesWithText("Download this picture").fetchSemanticsNodes().size)
        assertEquals(1, composeRule.onAllNodesWithText("Download all 3").fetchSemanticsNodes().size)
    }
}
