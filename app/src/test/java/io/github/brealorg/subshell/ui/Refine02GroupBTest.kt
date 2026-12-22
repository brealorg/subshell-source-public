package io.github.brealorg.subshell.ui

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.communityposts.FollowedPost
import io.github.brealorg.subshell.communityposts.FollowedPostStop
import io.github.brealorg.subshell.communityposts.FollowedPostStore
import io.github.brealorg.subshell.communityposts.canFollowAgain
import io.github.brealorg.subshell.data.diagnostics.RedditRateLimitSnapshot
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.screens.ThreadFindStop
import io.github.brealorg.subshell.ui.screens.newCommentStepTargets
import io.github.brealorg.subshell.ui.screens.liveThreadDelayMs
import io.github.brealorg.subshell.ui.screens.liveThreadWaitMinutes
import io.github.brealorg.subshell.ui.screens.threadFindCoverageLabel
import io.github.brealorg.subshell.update.androidAllowsNotifications
import io.github.brealorg.subshell.widget.PostsWidgetContent
import io.github.brealorg.subshell.widget.PostsWidgetSource
import io.github.brealorg.subshell.widget.postsWidgetContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** REFINE02 group B: small features missing beside ones that are there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Refine02GroupBTest {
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

    /** REFINE02_ANDROID_TURNED_OFF_NOTIFICATIONS_IS_SAID_V1 */
    @Test
    fun notificationsAndroidTurnedOffAreSeen() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(manager).setNotificationsEnabled(true)
        assertTrue(androidAllowsNotifications(context))

        shadowOf(manager).setNotificationsEnabled(false)
        assertFalse("turned off in Android's settings", androidAllowsNotifications(context))

        shadowOf(manager).setNotificationsEnabled(true)
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertFalse("the permission refused", androidAllowsNotifications(context))
    }

    /** REFINE02_A_STOPPED_POST_CAN_BE_FOLLOWED_AGAIN_V1 */
    @Test
    fun aQuietPostStartsAgainWithASilentFirstCheckAndAnArchivedOneDoesNot() {
        val store = FollowedPostStore(context)
        val account = "reddit:refine02"
        store.follow(account, FollowedPost("quiet", followedAtEpochMillis = 1L, commentCount = 40, watermark = 9, checkedAtEpochMillis = 5, quietChecks = 3, nextCheckAtEpochMillis = 99, stopped = FollowedPostStop.QUIET))
        store.follow(account, FollowedPost("old", followedAtEpochMillis = 2L, stopped = FollowedPostStop.ARCHIVED))

        assertTrue(store.followAgain(account, "t3_quiet", nowEpochMillis = 1_000L))
        val again = store.posts(account).single { it.postId == "quiet" }
        assertNull(again.stopped)
        assertNull("the first check after is silent", again.commentCount)
        assertNull(again.watermark)
        assertEquals(0, again.quietChecks)
        assertEquals(0L, again.nextCheckAtEpochMillis)
        assertEquals(1_000L, again.followedAtEpochMillis)

        assertFalse(store.followAgain(account, "old", nowEpochMillis = 1_000L))
        assertEquals(FollowedPostStop.ARCHIVED, store.posts(account).single { it.postId == "old" }.stopped)
        assertTrue(FollowedPostStop.LIMIT.canFollowAgain())
        assertFalse(FollowedPostStop.LOCKED.canFollowAgain())
        assertFalse(FollowedPostStop.REMOVED.canFollowAgain())
        assertFalse((null as FollowedPostStop?).canFollowAgain())
    }

    private fun budget(remaining: Int, resetSeconds: Int?, at: Long = 0L) =
        RedditRateLimitSnapshot(remaining, used = null, resetSeconds = resetSeconds, atEpochMs = at, lowestRemaining = remaining, lowestAtEpochMs = at)

    /** REFINE02_LIVE_SLOWS_DOWN_BEFORE_REDDIT_SAYS_STOP_V1 */
    @Test
    fun liveSlowsDownAsTheBudgetRunsLowAndSaysHowLongToWait() {
        assertEquals(15_000L, liveThreadDelayMs(null, 0L))
        assertEquals(15_000L, liveThreadDelayMs(budget(800, 300), 0L))
        assertEquals(60_000L, liveThreadDelayMs(budget(300, 300), 0L))
        assertEquals("waits for the window, a second past it", 121_000L, liveThreadDelayMs(budget(50, 120), 0L))
        assertEquals("at most ten minutes", 600_000L, liveThreadDelayMs(budget(50, 3_000), 0L))
        assertEquals("a window passed counts as new", 15_000L, liveThreadDelayMs(budget(50, 120), 200_000L))

        assertEquals(10, liveThreadWaitMinutes(null, 0L))
        assertEquals(2, liveThreadWaitMinutes(budget(0, 90), 0L))
        assertEquals(1, liveThreadWaitMinutes(budget(0, 10), 0L))
    }

    /** REFINE02_FIND_SAYS_WHY_IT_STOPPED_V1 */
    @Test
    fun findSaysWhyItStopped() {
        fun res(stop: ThreadFindStop?) = (threadFindCoverageLabel(40, 300, loading = false, stop = stop) as UiText.Resource).id
        assertEquals(R.string.thread_find_waiting_for_reddit, res(ThreadFindStop.WAITING_FOR_REDDIT))
        assertEquals(R.string.thread_find_paused_at_limit, res(ThreadFindStop.AT_LIMIT))
        assertEquals(R.string.thread_find_part_failed, res(ThreadFindStop.PART_FAILED))
    }

    private fun comment(id: String, vararg children: Comment) =
        Comment(id = id, author = "a", age = "1h", body = "b", score = 1, depth = 0, accent = 0L, children = children.toList())

    /** REFINE02_A_NEW_COMMENTS_BADGE_STEPS_TO_THEM_V1 */
    @Test
    fun newCommentsAreSteppedThroughInTheOrderTheThreadShowsThem() {
        val thread = listOf(comment("a", comment("a1", comment("a1x")), comment("a2")), comment("b"))
        assertEquals(listOf("a1x", "a2", "b"), newCommentStepTargets(thread, setOf("b", "a2", "a1x")).map { it.id })
        assertEquals(emptyList<String>(), newCommentStepTargets(thread, emptySet()).map { it.id })
    }

    /** REFINE02_EVERY_RECENTS_SECTION_HAS_THE_SAME_ACTIONS_V1 */
    @Test
    fun eachRecentItemCanBeRemovedAndPutBack() {
        val searches = mutableMapOf<String, List<String>>()
        val index = mutableMapOf<String, List<SearchIndexEntry>>()
        val visits = mutableMapOf<String, List<RecentCommunityVisit>>()
        val state = SubshellState(
            loadSearchHistory = { listOf("cats", "dogs") },
            persistSearchHistory = { id, list -> searches[id] = list },
            loadSearchIndex = { listOf(SearchIndexEntry(SearchIndexKind.USER, "spez", "spez", lastSelectedEpochMs = 1L)) },
            persistSearchIndex = { id, list -> index[id] = list },
            loadRecentCommunityVisits = { listOf(RecentCommunityVisit("android", 2L), RecentCommunityVisit("space", 1L)) },
            persistRecentCommunityVisits = { id, list -> visits[id] = list },
        )
        val beforeSearches = state.recentSearches.toList()
        state.removeRecentSearch("cats")
        assertEquals(listOf("dogs"), state.recentSearches.toList())
        state.restoreRecentSearches(beforeSearches)
        assertEquals(listOf("cats", "dogs"), state.recentSearches.toList())
        assertEquals(listOf("cats", "dogs"), searches.values.last())

        val beforeIndex = state.searchIndexEntries.toList()
        state.removeSearchIndexEntry(SearchIndexKind.USER, "SPEZ")
        assertTrue(state.searchIndexEntries.isEmpty())
        state.restoreSearchIndex(beforeIndex)
        assertEquals(listOf("spez"), state.searchIndexEntries.map { it.key })

        val beforeVisits = state.recentCommunityVisits.toList()
        state.removeRecentCommunity("r/Android")
        assertEquals(listOf("space"), state.recentCommunityVisits.map { it.communityName })
        state.clearRecentCommunities()
        assertTrue(state.recentCommunityVisits.isEmpty())
        state.restoreRecentCommunities(beforeVisits)
        assertEquals(listOf("android", "space"), state.recentCommunityVisits.map { it.communityName })
        assertEquals(listOf("android", "space"), visits.values.last().map { it.communityName })
    }

    /** REFINE02_EACH_MAIN_FEED_KEEPS_ITS_SORT_V1 */
    @Test
    fun eachMainFeedKeepsItsOwnSort() {
        val state = SubshellState()
        state.selectFeedSource(FeedSource.HOME)
        state.updateFeedSort(FeedSort.TOP)
        state.selectFeedSource(FeedSource.POPULAR)
        assertEquals("Popular starts on its own default", FeedSort.HOT, state.feedSort)
        state.updateFeedSort(FeedSort.NEW)
        state.selectFeedSource(FeedSource.HOME)
        assertEquals(FeedSort.TOP, state.feedSort)
        state.selectFeedSource(FeedSource.POPULAR)
        assertEquals(FeedSort.NEW, state.feedSort)
    }

    private fun post(id: String, nsfw: Boolean = false) = Post(
        id = id,
        community = "r/test",
        author = "someone",
        age = "1h",
        title = "Post $id",
        score = 1,
        comments = 0,
        kind = PostKind.TEXT,
        nsfw = nsfw,
    )

    /** REFINE02_THE_POSTS_WIDGET_SAYS_HOW_OLD_AND_WHY_EMPTY_V1 */
    @Test
    fun theWidgetSaysWhenItWasReadAndWhyNothingShows() {
        fun content(posts: List<Post>, at: Long?) = postsWidgetContent(
            accountStableId = "reddit:me",
            source = PostsWidgetSource.Home,
            posts = posts,
            hidesContent = false,
            showNsfwPosts = false,
            hiddenCommunities = emptySet(),
            updatedEpochMs = at,
        ) as PostsWidgetContent.Shown

        val shown = content(listOf(post("t3_a")), at = 1_700_000_000_000L)
        assertEquals(1_700_000_000_000L, shown.updatedEpochMs)
        assertFalse(shown.allLeftOut)
        assertTrue("every post filtered", content(listOf(post("t3_n", nsfw = true)), at = 1L).allLeftOut)
        assertFalse("Reddit gave none", content(emptyList(), at = 1L).allLeftOut)
        assertNull("never read", content(emptyList(), at = 0L).updatedEpochMs)
    }
}
