package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.FakeSubshellRepository
import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.RepositoryQueryKey
import io.github.brealorg.subshell.data.RepositoryResult
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.SubshellRepository
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.CustomFeedPostsUiState
import io.github.brealorg.subshell.data.account.CustomFeedSummary
import io.github.brealorg.subshell.data.customFeedPostsQueryKey
import io.github.brealorg.subshell.harness.ProvideTestVideoPlayback
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.offline.OfflineCopiesShown
import io.github.brealorg.subshell.offline.OfflineCopyShown
import io.github.brealorg.subshell.ui.screens.CommunityScreen
import io.github.brealorg.subshell.ui.screens.CustomFeedBrowser
import io.github.brealorg.subshell.ui.screens.HomeScreen
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * OFFLINEREVIEW02_A_COPY_IN_THE_FEEDS_PLACE_LOADS_NO_LIVE_PAGES_V1, through the screens: Home, a
 * community and a custom feed each ask for their next page while the list ends on screen, and ask
 * nothing while an offline copy stands in the feed's place. Each case first proves the screen does
 * ask without the copy, so a quiet screen is not taken for a guarded one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h2400dp")
class ReviewSince113WiringComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val alice = AccountSessionSummary(
        stableId = "reddit:alice",
        username = "alice",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )
    private val communityName = SampleData.posts.first().community
    private val saved = listOf(SampleData.posts.first().copy(id = "t3_saved_copy", title = "Saved copy"))
    private var appends = 0

    @Before
    fun setUp() {
        ensureWorkManagerInitialized(ApplicationProvider.getApplicationContext<Application>())
        OfflineCopiesShown.clear()
    }

    @After
    fun tearDown() = OfflineCopiesShown.clear()

    private fun signedInState() = SubshellState(
        repository = OnePostAndMoreRepository(),
        initialAccountSessions = listOf(alice),
        initialActiveAccountId = alice.stableId,
        initialInteractionSideConfigured = true,
    )

    private fun copyIn(key: RepositoryQueryKey) {
        OfflineCopiesShown.show(key, OfflineCopyShown(saved, savedAtEpochMillis = 1_765_400_000_000L, afterTheFeed = false))
    }

    private fun home(withCopy: Boolean): Int {
        val state = signedInState()
        val key = mainPostFeedQueryKey(state.activeAccountSession, state.feedSource, state.feedSort, state.listingTimePeriod)
        state.ensurePostPaging(key)
        assertEquals("more", state.postPagingSnapshot(key).nextCursor)
        if (withCopy) copyIn(key)
        val coordinator = testVideoPlaybackCoordinator(ApplicationProvider.getApplicationContext<Application>())
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalVideoPlaybackCoordinator provides coordinator) {
                    HomeScreen(
                        state = state,
                        onRefreshRedditFeed = { _, _, _, _ -> },
                        onAppendRedditFeed = { _, _, _, _ -> appends += 1 },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(10_000L)
        composeRule.waitForIdle()
        return appends
    }

    private fun community(withCopy: Boolean): Int {
        val state = signedInState()
        val key = communityPostFeedQueryKey(state.activeAccountSession, communityName, state.communitySort, state.listingTimePeriod)
        state.ensurePostPaging(key)
        assertEquals("more", state.postPagingSnapshot(key).nextCursor)
        if (withCopy) copyIn(key)
        val coordinator = testVideoPlaybackCoordinator(ApplicationProvider.getApplicationContext<Application>())
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(LocalVideoPlaybackCoordinator provides coordinator) {
                    CommunityScreen(
                        communityName = communityName,
                        state = state,
                        onRefreshRedditFeed = { _, _, _, _ -> },
                        onAppendRedditFeed = { _, _, _, _ -> appends += 1 },
                        onBack = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(10_000L)
        composeRule.waitForIdle()
        return appends
    }

    private fun customFeed(withCopy: Boolean): Int {
        val feed = CustomFeedSummary("/user/alice/m/films/", "films", "", "private", listOf(communityName))
        if (withCopy) copyIn(customFeedPostsQueryKey(alice.stableId, feed.path))
        val postsState = CustomFeedPostsUiState(
            accountStableId = alice.stableId,
            feedPath = feed.path,
            posts = listOf(SampleData.posts.first()),
            nextCursor = "more",
            contentRevision = 1L,
        )
        composeRule.setContent {
            ProvideTestVideoPlayback {
                SubshellTheme {
                    CustomFeedBrowser(
                        modifier = Modifier,
                        state = SubshellState(initialCommentActionPlacement = CommentActionPlacement.RIGHT),
                        accountStableId = alice.stableId,
                        feed = feed,
                        postsState = postsState,
                        contentPadding = PaddingValues(),
                        onBack = {},
                        onRefresh = {},
                        onLoadInitial = {},
                        onAppend = { appends += 1 },
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(10_000L)
        composeRule.waitForIdle()
        return appends
    }

    @Test
    fun homeAsksForMoreWithoutACopy() = assertTrue("appends: $appends", home(withCopy = false) > 0)

    @Test
    fun homeAsksNothingBehindACopy() = assertEquals(0, home(withCopy = true))

    @Test
    fun aCommunityAsksForMoreWithoutACopy() = assertTrue("appends: $appends", community(withCopy = false) > 0)

    @Test
    fun aCommunityAsksNothingBehindACopy() = assertEquals(0, community(withCopy = true))

    @Test
    fun aCustomFeedAsksForMoreWithoutACopy() = assertTrue("appends: $appends", customFeed(withCopy = false) > 0)

    @Test
    fun aCustomFeedAsksNothingBehindACopy() = assertEquals(0, customFeed(withCopy = true))
}

/** One post per page and a cursor, so a tall screen always has room for the next page. */
private class OnePostAndMoreRepository(
    private val delegate: FakeSubshellRepository = FakeSubshellRepository(),
) : SubshellRepository by delegate {
    override fun posts(request: RepositoryPageRequest): RepositoryResult<List<Post>> {
        val result = delegate.posts(request)
        return if (result is RepositoryResult.Content) result.copy(value = result.value.take(1), nextCursor = "more") else result
    }
}
