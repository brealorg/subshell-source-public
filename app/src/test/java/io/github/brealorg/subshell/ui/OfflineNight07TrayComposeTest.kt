package io.github.brealorg.subshell.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import io.github.brealorg.subshell.data.account.CustomFeedPostsFailureKind
import io.github.brealorg.subshell.data.account.CustomFeedPostsUiState
import io.github.brealorg.subshell.data.account.CustomFeedSummary
import io.github.brealorg.subshell.data.customFeedPostsQueryKey
import io.github.brealorg.subshell.harness.ProvideTestVideoPlayback
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.offline.OfflineCopiesShown
import io.github.brealorg.subshell.offline.OfflineCopyShown
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import io.github.brealorg.subshell.ui.screens.CustomFeedBrowser
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * OFFLINENIGHT07_THE_COPY_ROW_IS_THE_ONLY_WORD_ON_A_FAILED_REFRESH_V1: over a copy, the row says there
 * is no connection; the refresh tray said it again. Load-more failures still reach the tray.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class OfflineNight07TrayComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val feed = CustomFeedSummary("/user/me/m/films/", "films", "", "private", listOf("movies"))

    private fun post(id: String) = Post(
        id = "t3_$id",
        community = "movies",
        author = "someone",
        age = "1h",
        title = "Post $id",
        score = 1,
        comments = 0,
        kind = PostKind.TEXT,
    )

    @Before
    fun setUp() = OfflineCopiesShown.clear()

    @After
    fun tearDown() = OfflineCopiesShown.clear()

    private fun render(failedAppend: Boolean, copy: Boolean): ViewportErrorHostState {
        if (copy) {
            OfflineCopiesShown.show(
                customFeedPostsQueryKey(ACCOUNT, feed.path),
                OfflineCopyShown(listOf(post("saved")), savedAtEpochMillis = 1_765_400_000_000L, afterTheFeed = false),
            )
        }
        val host = ViewportErrorHostState()
        val state = CustomFeedPostsUiState(
            accountStableId = ACCOUNT,
            feedPath = feed.path,
            posts = listOf(post("a")),
            nextCursor = if (failedAppend) "c1" else null,
            failureKind = CustomFeedPostsFailureKind.TRANSPORT,
            failureRetryable = true,
            failedAppend = failedAppend,
            contentRevision = 1L,
        )
        composeRule.setContent {
            ProvideTestVideoPlayback {
                SubshellTheme {
                    CompositionLocalProvider(LocalViewportErrorHostState provides host) {
                        CustomFeedBrowser(
                            modifier = Modifier,
                            state = SubshellState(initialCommentActionPlacement = CommentActionPlacement.RIGHT),
                            accountStableId = ACCOUNT,
                            feed = feed,
                            postsState = state,
                            contentPadding = PaddingValues(),
                            onBack = {},
                            onRefresh = {},
                            onLoadInitial = {},
                            onAppend = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        return host
    }

    @Test
    fun aFailedRefreshOverACopyLeavesTheTrayEmpty() {
        assertNull(render(failedAppend = false, copy = true).currentRequest)
    }

    @Test
    fun aFailedRefreshWithoutACopyStillReachesTheTray() {
        assertEquals("Couldn't refresh the feed", render(failedAppend = false, copy = false).currentRequest?.presentation?.title?.s)
    }

    @Test
    fun aFailedLoadMoreOverACopyStillReachesTheTray() {
        assertEquals("Couldn't load more posts", render(failedAppend = true, copy = true).currentRequest?.presentation?.title?.s)
    }

    private companion object {
        const val ACCOUNT = "reddit:me"
    }
}
