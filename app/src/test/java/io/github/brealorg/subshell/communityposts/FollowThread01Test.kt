package io.github.brealorg.subshell.communityposts

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.PostFollowRequest
import io.github.brealorg.subshell.data.auth.CommunityReadFailure
import io.github.brealorg.subshell.data.auth.FollowedThreadRead
import io.github.brealorg.subshell.data.auth.ThreadComment
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostFollowResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostFollowWriter
import io.github.brealorg.subshell.data.auth.reddit.RedditFollowedThreadListingDto
import io.github.brealorg.subshell.data.auth.reddit.toFollowedThread
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.cache.SoftwareAesCipher
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.inbox.CommunityActivityRules
import io.github.brealorg.subshell.inbox.communityActivityGroups
import io.github.brealorg.subshell.inbox.communityActivityReadElsewhere
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.ui.SubshellSettings
import io.github.brealorg.subshell.ui.SubshellState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** FOLLOWTHREAD01_*: following a post keeps it on the phone and finds its new comments. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FollowThread01Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val account = "reddit:first"
    private val me = "me_user"
    private val sealBefore = CachePayloadSeal.production
    private val minute = 60_000L
    private val start = 1_000L * 24 * 60 * minute

    @Before
    fun setUp() {
        CachePayloadSeal.production = { CipherCachePayloadSeal(SoftwareAesCipher(keyByte = 1)) }
        ensureWorkManagerInitialized(context)
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        context.getSharedPreferences(COMMUNITY_POST_SEEN_PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        CachePayloadSeal.production = sealBefore
    }

    private fun comment(id: String, parent: String? = null, author: String = "someone", body: String = "text $id", post: String = "p1") =
        ThreadComment(id, post, parent, author, body)

    private class Reads(
        var count: Long = 10,
        var topLevel: List<ThreadComment> = emptyList(),
        var stream: List<ThreadComment>? = emptyList(),
        var own: Set<String> = emptySet(),
        var hidden: Set<String> = emptySet(),
        var author: String = "op",
        var locked: Boolean = false,
        var archived: Boolean = false,
        var removed: Boolean = false,
        var failure: CommunityReadFailure? = null,
    ) : FollowedPostReads {
        var streamReads = 0
        var threadReads = 0
        override suspend fun thread(postId: String): FollowedThreadRead {
            threadReads += 1
            failure?.let { throw it }
            return FollowedThreadRead(
                "android", "A title", author, "/r/android/comments/$postId/x/", false,
                count, locked, archived, removed, topLevel,
            )
        }

        override suspend fun communityComments(community: String): List<ThreadComment>? {
            streamReads += 1
            return stream
        }

        override suspend fun ownCommentIds() = own
        override suspend fun hiddenAuthor(): (String, String) -> Boolean = { author, _ -> author in hidden }
    }

    private inner class Checks(val reads: Reads) {
        val store = FollowedPostStore(context)
        val news = mutableListOf<FollowedPostNews>()
        var now = start

        init {
            store.follow(account, FollowedPost("p1", followedAtEpochMillis = start))
        }

        fun run(): FollowedPostCheckRun = runBlocking {
            runFollowedPostCheck(
                posts = store.posts(account),
                reads = reads,
                username = me,
                nowEpochMillis = now,
                recordFailure = {},
                save = { from, post -> store.saveCheck(account, from, post) },
                record = { news += it },
                notify = { 1 },
            )
        }.also { now += 15 * minute }

        val post get() = store.posts(account).single()
    }

    // FOLLOWTHREAD01_THE_FIRST_CHECK_IS_SILENT_V1
    @Test
    fun theFirstCheckOnlyLearnsWhatIsThere() {
        val checks = Checks(Reads(count = 10, topLevel = listOf(comment("a5")), stream = listOf(comment("a7", post = "other"))))
        assertEquals(FollowedPostCheckRun(0, 0, false), checks.run())
        assertEquals(10L, checks.post.commentCount)
        assertEquals("A title", checks.post.title)
        assertEquals(redditCommentOrdinal("a7"), checks.post.watermark)
        assertEquals(0, checks.run().found)
    }

    // FOLLOWTHREAD01_NEW_COMMENTS_ARE_COUNTED_BY_REDDIT_V1
    @Test
    fun aReplyInAnOldBranchIsCountedAndTheStreamSaysWhoWroteIt() {
        val reads = Reads(count = 10, topLevel = listOf(comment("a5")), stream = listOf(comment("a5")))
        val checks = Checks(reads)
        checks.run()
        reads.count = 12
        reads.stream = listOf(comment("a9", parent = "a1", author = "ann", body = "hello"), comment("a8", post = "other"), comment("a6", parent = "a5"), comment("a5"))
        assertEquals(2, checks.run().found)
        assertEquals("ann", checks.news.single().newest?.author)
        // The same answer again brings nothing.
        assertEquals(0, checks.run().found)
    }

    // FOLLOWREVIEW01_A_CHECK_COUNTS_ONLY_FROM_WHAT_IT_STARTED_WITH_V1
    @Test
    fun twoChecksStartedTogetherCountTheNewCommentsOnce() {
        val reads = Reads(count = 10, topLevel = listOf(comment("a5")), stream = listOf(comment("a5")))
        val checks = Checks(reads)
        checks.run()
        reads.count = 12
        reads.stream = listOf(comment("a9", parent = "a1", author = "ann"), comment("a6", parent = "a5"), comment("a5"))
        // The check after a follow and the periodic one read the same stored post.
        val startedFrom = checks.store.posts(account)
        fun check() = runBlocking {
            runFollowedPostCheck(
                posts = startedFrom,
                reads = reads,
                username = me,
                nowEpochMillis = checks.now,
                recordFailure = {},
                save = { from, post -> checks.store.saveCheck(account, from, post) },
                record = { checks.news += it },
                notify = { 1 },
            )
        }
        assertEquals(2, check().found)
        assertEquals(FollowedPostCheckRun(0, 0, false), check())
        assertEquals(1, checks.news.size)
    }

    @Test
    fun inABusyCommunityTheCountDecides() {
        val reads = Reads(count = 100, topLevel = listOf(comment("a5")), stream = listOf(comment("a5")))
        val checks = Checks(reads)
        checks.run()
        reads.count = 140
        // The stream does not reach back to the last check.
        reads.stream = listOf(comment("z9", parent = "a1"), comment("z8", post = "other"))
        assertEquals(40, checks.run().found)
    }

    @Test
    fun aFallingCountIsNotNewCommentsWhenItRisesAgain() {
        val reads = Reads(count = 10, stream = null)
        val checks = Checks(reads)
        checks.run()
        reads.count = 8
        assertEquals(0, checks.run().found)
        reads.count = 10
        assertEquals(0, checks.run().found)
    }

    @Test
    fun ownHiddenMentioningAndAnsweringCommentsAreLeftOut() {
        val reads = Reads(count = 10, stream = listOf(comment("a1")), own = setOf("mine"), hidden = setOf("blocked"))
        val checks = Checks(reads)
        checks.run()
        reads.count = 15
        reads.stream = listOf(
            comment("a7", parent = "x", author = "Me_User"),
            comment("a6", parent = "x", author = "blocked"),
            comment("a5", parent = "mine"),
            comment("a4", parent = "x", body = "ask u/me_user"),
            comment("a3", parent = "x", author = "ann"),
            comment("a1"),
        )
        assertEquals(1, checks.run().found)
        assertEquals("ann", checks.news.single().newest?.author)
    }

    @Test
    fun anAnswerToTheReadersOwnPostIsLeftToTheInbox() {
        val reads = Reads(count = 1, stream = listOf(comment("a1")), author = me)
        val checks = Checks(reads)
        checks.run()
        reads.count = 2
        reads.topLevel = listOf(comment("a2"))
        reads.stream = listOf(comment("a2"), comment("a1"))
        assertEquals(0, checks.run().found)
        assertTrue(checks.news.isEmpty())
    }

    // FOLLOWTHREAD01_A_QUIET_THREAD_IS_READ_ONCE_AN_HOUR_V1
    @Test
    fun aQuietThreadIsReadOnceAnHourUntilItMoves() {
        val reads = Reads(stream = listOf(comment("a1")))
        val checks = Checks(reads)
        repeat(4) { checks.run() }
        assertEquals(4, reads.threadReads)
        assertEquals(1, reads.streamReads)
        repeat(3) { checks.run() }
        assertEquals(4, reads.threadReads)
        reads.count = 11
        reads.stream = listOf(comment("a2", parent = "a1"), comment("a1"))
        assertEquals(1, checks.run().found)
        checks.run()
        assertEquals(6, reads.threadReads)
    }

    @Test
    fun aLockedArchivedRemovedOrQuietPostIsNoLongerChecked() {
        fun stopAfter(days: Int = 0, change: Reads.() -> Unit): FollowedPostStop? {
            context.getSharedPreferences(COMMUNITY_POST_SEEN_PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
            val reads = Reads()
            val checks = Checks(reads)
            checks.run()
            repeat(days) {
                checks.run()
                checks.now += 24 * 60 * minute
            }
            reads.change()
            checks.run()
            return checks.post.stopped
        }
        assertEquals(FollowedPostStop.LOCKED, stopAfter { locked = true })
        assertEquals(FollowedPostStop.ARCHIVED, stopAfter { archived = true })
        assertEquals(FollowedPostStop.REMOVED, stopAfter { removed = true })
        assertEquals(FollowedPostStop.REMOVED, stopAfter { failure = CommunityReadFailure(FailureDetails(httpStatusCode = 404)) })
        assertNull(stopAfter { failure = CommunityReadFailure(FailureDetails(httpStatusCode = 503)) })
        assertNull(stopAfter(days = 5) {})
        assertEquals(FollowedPostStop.QUIET, stopAfter(days = 8) {})
    }

    @Test
    fun theFirstCheckAfterAWeekWithoutOneIsSilentToo() {
        val reads = Reads(count = 10, stream = listOf(comment("a1")))
        val checks = Checks(reads)
        checks.run()
        checks.now += 8L * 24 * 60 * minute
        reads.count = 40
        reads.stream = listOf(comment("a9"))
        assertEquals(0, checks.run().found)
        assertTrue(checks.news.isEmpty())
        reads.count = 41
        reads.stream = listOf(comment("aa"), comment("a9"))
        assertEquals(1, checks.run().found)
    }

    @Test
    fun whatACheckFoundIsDroppedWhenTheReaderStoppedMeanwhile() {
        val reads = Reads(stream = listOf(comment("a1")))
        val checks = Checks(reads)
        checks.run()
        val before = checks.store.posts(account)
        checks.store.forgetAccount(account)
        reads.count = 12
        reads.stream = listOf(comment("a3"), comment("a2"), comment("a1"))
        val run = runBlocking {
            runFollowedPostCheck(before, reads, me, checks.now, {}, { from, post -> checks.store.saveCheck(account, from, post) }, { checks.news += it }, { 1 })
        }
        assertEquals(0, run.found)
        assertTrue(checks.news.isEmpty())
        assertTrue(checks.store.posts(account).isEmpty())
    }

    // FOLLOWTHREAD01_TEN_POSTS_ARE_CHECKED_V1
    @Test
    fun anEleventhPostLeavesTheOldestUnchecked() {
        val store = FollowedPostStore(context)
        (1..11).forEach { store.follow(account, FollowedPost("q$it", followedAtEpochMillis = it.toLong())) }
        assertEquals(10, store.posts(account).count { it.checked })
        assertEquals(FollowedPostStop.LIMIT, store.posts(account).last { it.postId == "q1" }.stopped)
        store.follow(account, FollowedPost("q1", followedAtEpochMillis = 99))
        assertEquals("q1", store.posts(account).first().postId)
        assertTrue(store.posts(account).first().checked)
        // Another account has its own list, and nothing names the post in plain text.
        assertTrue(store.posts("reddit:second").isEmpty())
        val raw = context.getSharedPreferences(COMMUNITY_POST_SEEN_PREFERENCES, Context.MODE_PRIVATE).all.toString()
        assertFalse(raw.contains("followedAtEpochMillis"))
    }

    private fun entry(id: String = "p1", count: Int = 2, at: Long = start, nsfw: Boolean = false, community: String = "android") = CommunityActivityEntry(
        stream = CommunityStream.FOLLOWED, community = community, thingId = FOLLOWED_POST_THING_PREFIX + id, postId = id,
        title = "Title $id", excerpt = "hello", author = "ann", permalink = "/r/$community/comments/$id/x/",
        nsfw = nsfw, foundAtEpochMillis = at, count = count,
    )

    // FOLLOWTHREAD01_ONE_ROW_PER_FOLLOWED_POST_V1
    @Test
    fun aFollowedPostHasOneRowThatCountsOnUntilItIsRead() {
        val activity = CommunityActivityStore(context)
        activity.recordFollowed(account, entry(count = 2), start)
        assertEquals(5, activity.recordFollowed(account, entry(count = 3, at = start + 1), start + 1)?.count)
        activity.recordFollowed(account, entry("p2", at = start + 1), start + 1)
        val rules = CommunityActivityRules(showNsfw = true, isCommunityMuted = { true }, isCommunityHidden = { false }, readPostIds = setOf("p1"))
        val groups = communityActivityGroups(activity.entries(account, start + 1), rules)
        assertEquals(listOf("p1", "p2"), groups.map { it.entries.single().postId }.sorted())
        assertEquals(2, groups.map { it.id }.distinct().size)
        // Reading the post earlier says nothing about the comments that came after.
        assertTrue(groups.all { it.unread })
        val opened = communityActivityReadElsewhere(activity.entries(account, start + 1), setOf("p1", "p2"), null, openedPostId = "t3_p1")
        assertEquals(listOf("p1"), opened.map { it.postId })
        activity.markRead(account, opened.map { it.thingId }, start + 2)
        assertEquals(1, activity.recordFollowed(account, entry(count = 1, at = start + 3), start + 3)?.count)
    }

    @Test
    fun aCheckThatOutlivesALogoutKeepsNothing() {
        val activity = CommunityActivityStore(context)
        val generation = CommunityActivityStore.accountGeneration(account)
        forgetCommunityPostNotificationsForAccount(context, account)
        assertNull(activity.recordFollowed(account, entry(), start, generation))
        assertTrue(activity.entries(account, start).isEmpty())
    }

    private fun shown(): List<Notification> =
        shadowOf(context.getSystemService(NotificationManager::class.java)).activeNotifications.map { it.notification }

    private fun children() = shown().filter { it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }

    // FOLLOWTHREAD01_ONE_NOTIFICATION_PER_FOLLOWED_POST_V1
    @Test
    fun aPostHasOneNotificationThatIsUpdatedQuietly() {
        assertEquals(1, CommunityPostNotificationCenter.postFollowedPost(context, account, entry(count = 1)))
        assertEquals(1, CommunityPostNotificationCenter.postFollowedPost(context, account, entry(count = 4)))
        val child = children().single()
        assertEquals("4 new comments", child.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Title p1\nu/ann: hello", child.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertTrue(child.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals("Stop following", child.actions.single().title.toString())
        val nsfw = followedPostNotificationText(context.resources, entry(nsfw = true), hideContent = false)
        assertFalse((nsfw.title + nsfw.text).contains("hello") || nsfw.text.contains("Title"))
        val hidden = followedPostNotificationText(context.resources, entry(), hideContent = true)
        assertEquals("New comments in posts you follow", hidden.text)
        assertEquals("subshell", hidden.title)
    }

    @Test
    fun aCommentIsNotAnnouncedTwice() {
        assertTrue(followedPostNotifies("android", true, emptySet(), emptyList()))
        assertFalse(followedPostNotifies("android", false, emptySet(), emptyList()))
        assertFalse(followedPostNotifies("Android", true, setOf("android"), emptyList()))
        assertFalse(followedPostNotifies("Android", true, emptySet(), listOf("android")))
    }

    // FOLLOWTHREAD01_STOP_FOLLOWING_IS_SENT_ONCE_V1
    @Test
    fun stopFollowingTakesThePostAwayAndTellsRedditOnce() = runBlocking {
        val store = FollowedPostStore(context)
        store.follow(account, FollowedPost("p1", community = "android", followedAtEpochMillis = start))
        CommunityActivityStore(context).recordFollowed(account, entry(at = System.currentTimeMillis()), System.currentTimeMillis())
        CommunityPostNotificationCenter.postFollowedPost(context, account, entry())
        stopFollowingFromNotification(context, account, "p1", "android")
        assertTrue(store.posts(account).isEmpty())
        assertTrue(CommunityActivityStore(context).entries(account, System.currentTimeMillis()).isEmpty())
        // FOLLOWTHREAD01_THE_SUMMARY_GOES_WITH_ITS_LAST_NOTIFICATION_V1
        assertTrue(shown().isEmpty())
        val sent = mutableListOf<PostFollowRequest>()
        val lost = AuthenticatedPostFollowWriter { request ->
            sent += request
            throw java.io.IOException("lost")
        }
        sendPendingUnfollows(lost, store, account) {}
        sendPendingUnfollows(lost, store, account) {}
        assertEquals(listOf(PostFollowRequest(account, "t3_p1", followed = false)), sent)
    }

    @Test
    fun anUnsealedStopIsIgnored() {
        val store = FollowedPostStore(context)
        store.follow(account, FollowedPost("p1", community = "android", followedAtEpochMillis = start))
        val forged = FollowedPostStopReceiver.intent(context, account, entry()).putExtra("seal", "nope")
        FollowedPostStopReceiver().onReceive(context, forged)
        Thread.sleep(200)
        assertEquals(1, store.posts(account).size)
        FollowedPostStopReceiver().onReceive(context, FollowedPostStopReceiver.intent(context, account, entry()))
        val deadline = System.currentTimeMillis() + 5_000
        while (store.posts(account).isNotEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertTrue(store.posts(account).isEmpty())
    }

    @Test
    fun aSettledFollowIsListedAndAnUnfollowTakesItsNewsAway() {
        val post = SampleData.posts.first().copy(id = "ABC123", title = "Seen title", community = "r/android")
        FollowedPostDetails.remember(post)
        followSettled(context, PostFollowRequest(account, "t3_abc123", followed = true))
        val listed = FollowedPostStore(context).posts(account).single()
        assertEquals("Seen title", listed.title)
        assertEquals("android", listed.community)
        val now = System.currentTimeMillis()
        CommunityActivityStore(context).recordFollowed(account, entry("abc123", at = now), now)
        followSettled(context, PostFollowRequest(account, "t3_abc123", followed = false))
        assertTrue(FollowedPostStore(context).posts(account).isEmpty())
        assertTrue(CommunityActivityStore(context).entries(account, now).isEmpty())
        // Logout takes the list too.
        followSettled(context, PostFollowRequest(account, "t3_abc123", followed = true))
        forgetCommunityPostNotificationsForAccount(context, account)
        assertTrue(FollowedPostStore(context).posts(account).isEmpty())
    }

    @Test
    fun theMenuKnowsAStoredFollowAndForgetsOneStoppedElsewhere() {
        val state = SubshellState(
            initialAccountSessions = listOf(AccountSessionSummary(account, me, AccountSessionSource.AUTHENTICATED, AccountSessionState.CONNECTED)),
            initialActiveAccountId = account,
        )
        val sent = mutableListOf<PostFollowRequest>()
        state.setAuthenticatedPostFollowRequester { sent += it }
        val post = SampleData.posts.first().copy(id = "abc123")
        assertNull(state.effectivePostFollowed(post))
        val stored = FollowedPost("abc123", followedAtEpochMillis = 1)
        state.noteFollowedPosts("reddit:other", listOf(stored))
        assertNull(state.effectivePostFollowed(post))
        state.noteFollowedPosts(account, listOf(stored))
        assertEquals(true, state.effectivePostFollowed(post))
        state.noteFollowedPosts(account, emptyList())
        assertTrue(state.effectivePostFollowed(post) != true)
        state.noteFollowedPosts(account, listOf(stored))
        state.unfollowPost("abc123")
        assertEquals(listOf(PostFollowRequest(account, "t3_abc123", followed = false)), sent)
        assertEquals(false, state.effectivePostFollowed(post))
    }

    // FOLLOWTHREAD01_POSTS_YOU_FOLLOW_NOTIFY_V1
    @Test
    fun theTypeIsOnByDefaultAndInTheBackup() {
        assertTrue(SubshellSettings().notifyFollowedPosts)
        assertFalse(SubshellSettings.fromStorageMap(SubshellSettings(notifyFollowedPosts = false).toStorageMap()).notifyFollowedPosts)
        assertTrue(SubshellSettings.fromStorageMap(SubshellSettings().toStorageMap() - SubshellSettings.NOTIFY_FOLLOWED_POSTS).notifyFollowedPosts)
        assertTrue(followedPostNotificationsEnabled(context))
    }

    @Test
    fun aThreadAnswerIsRead() {
        val json = """[
            {"kind":"Listing","data":{"children":[{"kind":"t3","data":{"id":"p1","author":"op","title":"T","subreddit":"android",
              "permalink":"/r/android/comments/p1/t/","num_comments":42,"over_18":false,"locked":true,"archived":false,"removed_by_category":null}}]}},
            {"kind":"Listing","data":{"children":[
              {"kind":"t1","data":{"id":"C9","author":"ann","body":"hi","link_id":"t3_p1","parent_id":"t3_p1","replies":""}},
              {"kind":"t1","data":{"id":"c8","author":"bob","body":"re","link_id":"t3_p1","parent_id":"t1_C9"}},
              {"kind":"more","data":{"id":"c7","count":3,"children":["c7"]}}]}}]"""
        val thread = SubshellNetworkJson.providerJson
            .decodeFromString(ListSerializer(RedditFollowedThreadListingDto.serializer()), json).toFollowedThread()!!
        assertEquals(42L, thread.commentCount)
        assertTrue(thread.locked && !thread.archived && !thread.removed)
        assertEquals(listOf(null, "c9"), thread.comments.map { it.parentId })
    }
}
