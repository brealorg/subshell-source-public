package io.github.brealorg.subshell.offline

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.auth.CommentThreadCoordinator
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.RedditFeedSort
import io.github.brealorg.subshell.data.RedditMainFeed
import io.github.brealorg.subshell.data.RepositoryLoadOperation
import io.github.brealorg.subshell.data.RepositoryPageRequest
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommentFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommentLoader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditCommentResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditFeedTarget
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditFeedUpdateFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditFeedUpdateResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditFeedUpdater
import io.github.brealorg.subshell.data.auth.authenticatedRedditFeedQueryKey
import io.github.brealorg.subshell.data.cache.RoomSubshellCacheStore
import io.github.brealorg.subshell.data.cache.SubshellCacheDatabase
import io.github.brealorg.subshell.data.cache.offlineCopyQueryKey
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.network.NetworkPage
import io.github.brealorg.subshell.data.network.NetworkTransportFailureKind
import io.github.brealorg.subshell.auth.RedditFeedRequestCoordinator
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.ui.components.offlineTimeLabel
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** OFFLINENIGHT04: when a feed and a thread show what was saved, and when they do not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflineNight04ShownTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val database = Room.inMemoryDatabaseBuilder(context, SubshellCacheDatabase::class.java)
        .allowMainThreadQueries()
        .build()
    private val cache = RoomSubshellCacheStore(database)
    private val display = CachedOfflineCopyDisplay(cache = { cache }, ioDispatcher = Dispatchers.Unconfined)
    private val target = AuthenticatedRedditFeedTarget.main(RedditMainFeed.HOME, RedditFeedSort.NEW)
    private val feed = authenticatedRedditFeedQueryKey(ACCOUNT, target)

    @After
    fun close() {
        OfflineCopiesShown.clear()
        cache.close()
    }

    private fun post(id: String) = SampleData.posts.first().copy(id = "t3_$id")
    private fun saveCopy(at: Long, vararg ids: String) = cache.saveOfflineCopy(
        queryKey = offlineCopyQueryKey(ACCOUNT, "feed:home"),
        posts = ids.map(::post),
        savedAtEpochMs = at,
        keepSince = 0L,
        threadKey = { it },
    )
    private fun readFeed(at: Long, vararg ids: String) {
        val _ = cache.writeNetworkPostPage(
            request = RepositoryPageRequest(queryKey = feed, operation = RepositoryLoadOperation.REFRESH),
            page = NetworkPage(ids.map(::post), nextCursor = "next"),
            receivedAtEpochMs = at,
        )
    }
    private suspend fun ended(failure: FailureDetails?, failed: Boolean = true) =
        display.ended(ACCOUNT, target.offlineSourceKeyOrNull(), feed, failure, failed)
    private fun shown() = OfflineCopiesShown.shown.value[feed.value]

    @Test
    fun withoutANetworkAnEmptyOrOlderFeedShowsTheCopyInAnySort() = runBlocking {
        saveCopy(at = 500L, "a", "b")
        ended(NO_NETWORK)
        assertEquals(listOf("t3_a", "t3_b"), emptyList<Post>().withOfflineCopy(shown()).map(Post::id))
        assertEquals(500L, shown()?.savedAtEpochMillis)

        readFeed(at = 100L, "old")
        ended(NO_NETWORK)
        assertEquals(listOf("t3_a", "t3_b"), listOf(post("old")).withOfflineCopy(shown()).map(Post::id))
    }

    @Test
    fun aNewerFeedStaysFirstAndTheCopyFollowsIt() = runBlocking {
        saveCopy(at = 500L, "a", "b")
        readFeed(at = 900L, "b", "c")
        ended(NO_NETWORK)

        assertEquals(listOf("t3_b", "t3_c", "t3_a"), listOf(post("b"), post("c")).withOfflineCopy(shown()).map(Post::id))
        assertEquals("the stored feed is not written", listOf("t3_b", "t3_c"), cache.readPostFeedSnapshot(feed)?.posts?.map(Post::id))
    }

    @Test
    fun aCopyStartsAtItsTopOnceAndOnlyWhenItTakesTheFeedsPlace() {
        val copy = OfflineCopyShown(emptyList(), savedAtEpochMillis = 500L, afterTheFeed = false)
        assertTrue(OfflineCopiesShown.startsAtTheTop(feed, copy))
        assertEquals("back from a post", false, OfflineCopiesShown.startsAtTheTop(feed, copy))
        assertTrue("saved again", OfflineCopiesShown.startsAtTheTop(feed, copy.copy(savedAtEpochMillis = 900L)))
        assertEquals(false, OfflineCopiesShown.startsAtTheTop(feed, copy.copy(savedAtEpochMillis = 950L, afterTheFeed = true)))
    }

    @Test
    fun anAnswerFromRedditIsNotAMissingNetwork() = runBlocking {
        saveCopy(at = 500L, "a")
        ended(FailureDetails(httpStatusCode = 503))
        assertNull(shown())

        ended(NO_NETWORK)
        assertTrue(shown() != null)
        ended(null, failed = false)
        assertNull("the feed was read again", shown())
    }

    @Test
    fun theCopyIsThereBeforeTheFeedSaysItsReadEnded() {
        saveCopy(at = 500L, "a")
        var copyWhenItEnded: OfflineCopyShown? = null
        val coordinator = RedditFeedRequestCoordinator(
            scope = CoroutineScope(Dispatchers.Unconfined),
            updater = AuthenticatedRedditFeedUpdater { _, _, _ ->
                AuthenticatedRedditFeedUpdateResult.Failed(
                    AuthenticatedRedditFeedUpdateFailureKind.SESSION,
                    retryable = true,
                    details = NO_NETWORK,
                )
            },
            offlineCopies = object : OfflineCopyDisplay {
                override suspend fun ended(
                    accountStableId: String,
                    sourceKey: String?,
                    feed: io.github.brealorg.subshell.data.RepositoryQueryKey,
                    failure: FailureDetails?,
                    failed: Boolean,
                ) {
                    display.ended(accountStableId, sourceKey, feed, failure, failed)
                    copyWhenItEnded = shown()
                }
            },
        )
        coordinator.update(ACCOUNT, RepositoryLoadOperation.REFRESH, target)

        assertTrue(copyWhenItEnded != null)
        assertEquals(false, coordinator.uiState.value.inProgress)
    }

    // OFFLINEREVIEW01_A_FAILED_LOAD_MORE_KEEPS_THE_FEED_V1
    @Test
    fun aLoadMoreWithoutANetworkKeepsTheFeedTheReaderIsIn() {
        readFeed(at = 100L, "f1", "f2")
        saveCopy(at = 500L, "a")
        val coordinator = RedditFeedRequestCoordinator(
            scope = CoroutineScope(Dispatchers.Unconfined),
            updater = AuthenticatedRedditFeedUpdater { _, _, _ ->
                AuthenticatedRedditFeedUpdateResult.Failed(
                    AuthenticatedRedditFeedUpdateFailureKind.TRANSPORT,
                    retryable = true,
                    details = NO_NETWORK,
                )
            },
            offlineCopies = display,
        )
        coordinator.update(ACCOUNT, RepositoryLoadOperation.APPEND, target)
        assertNull(shown())
        assertEquals(RepositoryLoadOperation.APPEND, coordinator.uiState.value.failedOperation)

        coordinator.update(ACCOUNT, RepositoryLoadOperation.REFRESH, target)
        assertEquals(listOf("t3_a"), shown()?.posts?.map(Post::id))
    }

    // OFFLINEREVIEW01_A_FAILED_LOAD_MORE_KEEPS_THE_FEED_V1
    @Test
    fun aCustomFeedsLoadMoreWithoutANetworkAsksForNoCopy() {
        val failedEnds = mutableListOf<Boolean>()
        var online = true
        val reader = object : io.github.brealorg.subshell.data.auth.CustomFeedReader {
            override suspend fun load(accountStableId: String, preferredSession: io.github.brealorg.subshell.data.auth.StoredOAuthSession?) = error("not used")
            override suspend fun loadPosts(
                accountStableId: String,
                feedPath: String,
                after: String?,
                preferredSession: io.github.brealorg.subshell.data.auth.StoredOAuthSession?,
            ): io.github.brealorg.subshell.data.auth.CustomFeedPostReadResult = if (online) {
                io.github.brealorg.subshell.data.auth.CustomFeedPostReadResult.Loaded(listOf(post("f1")), "next")
            } else {
                io.github.brealorg.subshell.data.auth.CustomFeedPostReadResult.Failed(
                    io.github.brealorg.subshell.data.account.CustomFeedPostsFailureKind.TRANSPORT,
                    retryable = true,
                    details = NO_NETWORK,
                )
            }
            override suspend fun loadFeed(accountStableId: String, feedPath: String) = null
        }
        val coordinator = io.github.brealorg.subshell.auth.CustomFeedCoordinator(
            feedReader = reader,
            feedCreator = null,
            writeCapability = null,
            writeClientMode = null,
            scope = CoroutineScope(Dispatchers.Unconfined),
            offlineCopies = object : OfflineCopyDisplay {
                override suspend fun ended(
                    accountStableId: String,
                    sourceKey: String?,
                    feed: io.github.brealorg.subshell.data.RepositoryQueryKey,
                    failure: FailureDetails?,
                    failed: Boolean,
                ) {
                    failedEnds += failed
                }
            },
        )
        val path = "/user/me/m/cats/"
        coordinator.loadCustomFeedPosts(ACCOUNT, path, forceRefresh = false)
        online = false
        coordinator.appendCustomFeedPosts(ACCOUNT, path)
        assertEquals(listOf(false), failedEnds)
        coordinator.loadCustomFeedPosts(ACCOUNT, path, forceRefresh = true)
        assertEquals(listOf(false, true), failedEnds)
    }

    @Test
    fun theSourceOfAFeedIsItsNameWhateverTheSort() {
        assertEquals("feed:home", target.offlineSourceKeyOrNull())
        assertEquals("r:space", AuthenticatedRedditFeedTarget.community("Space", RedditFeedSort.TOP).offlineSourceKeyOrNull())
    }

    private class SavedThread(private val details: AuthenticatedRedditCommentResult) : AuthenticatedRedditCommentLoader {
        override suspend fun cached(accountStableId: String, postId: String, sort: RedditCommentSort): AuthenticatedRedditCommentResult =
            AuthenticatedRedditCommentResult.Loaded(
                comments = if (sort == RedditCommentSort.BEST) listOf(COMMENT) else emptyList(),
                fromCache = true,
            )
        override suspend fun synchronize(accountStableId: String, postId: String, sort: RedditCommentSort) = details
        override suspend fun loadMore(accountStableId: String, postId: String, sort: RedditCommentSort, moreNodeId: String) = error("unused")
        override suspend fun cacheSubmittedComment(
            accountStableId: String,
            postId: String,
            sort: RedditCommentSort,
            parentFullname: String,
            comment: Comment,
        ) = error("unused")
    }

    private fun threadWith(failure: AuthenticatedRedditCommentResult): List<String> {
        val coordinator = CommentThreadCoordinator(SavedThread(failure), CoroutineScope(Dispatchers.Unconfined))
        coordinator.loadRedditComments(ACCOUNT, "t3_a", RedditCommentSort.NEW)
        return coordinator.redditCommentsUiState.value.comments.map(Comment::id)
    }

    @Test
    fun theSavedCommentsOpenInAnotherSortOnlyWithoutANetwork() {
        fun failed(kind: AuthenticatedRedditCommentFailureKind, retryable: Boolean) =
            AuthenticatedRedditCommentResult.Failed(kind = kind, retryable = retryable, details = NO_NETWORK)
        assertEquals(listOf("t1_c"), threadWith(failed(AuthenticatedRedditCommentFailureKind.TRANSPORT, true)))
        assertEquals("the token ran out", listOf("t1_c"), threadWith(failed(AuthenticatedRedditCommentFailureKind.SESSION, true)))
        assertEquals(emptyList<String>(), threadWith(failed(AuthenticatedRedditCommentFailureKind.HTTP, true)))
    }

    @Test
    fun theTimeSaysTheDay() {
        val zone = ZoneId.of("Europe/Oslo")
        val saved = ZonedDateTime.of(2026, 12, 11, 15, 12, 0, 0, zone).toInstant().toEpochMilli()
        fun label(today: LocalDate) = offlineTimeLabel(context, saved, today, zone)
        assertEquals("today 3:12\u202fPM".filterNot(Char::isWhitespace), label(LocalDate.of(2026, 12, 11)).filterNot(Char::isWhitespace))
        assertTrue(label(LocalDate.of(2026, 12, 12)).startsWith("yesterday "))
        assertTrue(label(LocalDate.of(2026, 12, 20)).startsWith("Dec 11, 2026, "))
    }

    private companion object {
        const val ACCOUNT = "reddit:me"
        val NO_NETWORK = FailureDetails(retryable = true, transportKind = NetworkTransportFailureKind.entries.first())
        val COMMENT = Comment(id = "t1_c", author = "a", age = "1h", body = "b", score = 1, depth = 0, accent = 0L)
    }
}
