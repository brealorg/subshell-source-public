package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import io.github.brealorg.subshell.communityposts.communityPostWatchPreferenceKey
import io.github.brealorg.subshell.communityposts.readWatchedCommunityNames
import io.github.brealorg.subshell.communityposts.stopWatchingFromNotification
import io.github.brealorg.subshell.data.RedditAccountHistoryKind
import io.github.brealorg.subshell.data.RedditListingTimePeriod
import io.github.brealorg.subshell.data.RedditProfilePostSort
import io.github.brealorg.subshell.data.RedditProfilePostsOrder
import io.github.brealorg.subshell.data.auth.AuthInboxReadMutationResult
import io.github.brealorg.subshell.data.auth.AuthInboxReadMutationWriter
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxLoader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxSnapshot
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxTargetResult
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.error.LocalFailureKind
import io.github.brealorg.subshell.data.network.NetworkProtocolFailureKind
import io.github.brealorg.subshell.data.network.NetworkTransportFailureKind
import io.github.brealorg.subshell.data.network.reddit.redditAccountHistoryJsonRequest
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.data.redditAccountHistoryQueryKey
import io.github.brealorg.subshell.inbox.InboxMarkReadOutcome
import io.github.brealorg.subshell.inbox.markNotifiedItemRead
import io.github.brealorg.subshell.media.isNoSpaceLeft
import io.github.brealorg.subshell.model.ActivityKind
import io.github.brealorg.subshell.model.InboxItem
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.offline.OfflineCopiesShown
import io.github.brealorg.subshell.offline.OfflineCopyShown
import io.github.brealorg.subshell.offline.OfflineSourceKind
import io.github.brealorg.subshell.offline.offlineSaveTargetOf
import io.github.brealorg.subshell.ui.components.PostFilterChoice
import io.github.brealorg.subshell.ui.components.moderatorSheetAuthor
import io.github.brealorg.subshell.ui.components.postFilterChoices
import io.github.brealorg.subshell.ui.components.asWrittenIn
import io.github.brealorg.subshell.ui.screens.privateNotesMatching
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** REFINE03 group C: features that were half there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Refine03GroupCTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val sealBefore = io.github.brealorg.subshell.data.cache.CachePayloadSeal.production

    @Before
    fun softwareSeal() {
        io.github.brealorg.subshell.data.cache.CachePayloadSeal.production = {
            io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal(io.github.brealorg.subshell.data.cache.SoftwareAesCipher(keyByte = 1))
        }
        OfflineCopiesShown.clear()
    }

    @After
    fun restoreSeal() {
        io.github.brealorg.subshell.data.cache.CachePayloadSeal.production = sealBefore
        OfflineCopiesShown.clear()
    }

    /** REFINE03_A_PROFILES_COMMENTS_ARE_SORTED_AS_ITS_POSTS_V1 */
    @Test
    fun aProfilesCommentsAreReadInTheChosenOrder() {
        val top = RedditProfilePostsOrder(RedditProfilePostSort.TOP, RedditListingTimePeriod.WEEK)
        val newest = redditAccountHistoryQueryKey("reddit:a", "someone", RedditAccountHistoryKind.COMMENTS)
        assertEquals(
            "New keeps the key the comments were stored under",
            newest,
            redditAccountHistoryQueryKey("reddit:a", "someone", RedditAccountHistoryKind.COMMENTS, RedditProfilePostsOrder.DEFAULT),
        )
        assertNotEquals(newest, redditAccountHistoryQueryKey("reddit:a", "someone", RedditAccountHistoryKind.COMMENTS, top))

        val request = redditAccountHistoryJsonRequest("someone", RedditAccountHistoryKind.COMMENTS, order = top)
        assertTrue(request.queryParameters.toString(), "sort" to "top" in request.queryParameters)
        assertTrue(request.queryParameters.toString(), "t" to "week" in request.queryParameters)
        val hot = redditAccountHistoryJsonRequest(
            "someone",
            RedditAccountHistoryKind.COMMENTS,
            order = RedditProfilePostsOrder(RedditProfilePostSort.HOT, RedditListingTimePeriod.WEEK),
        )
        assertTrue("sort" to "hot" in hot.queryParameters)
        assertFalse("Hot takes no range", hot.queryParameters.any { it.first == "t" })
    }

    /** REFINE03_A_FAILED_SAVE_OR_SHARE_SAYS_WHY_V1 */
    @Test
    fun aFailedSaveOrShareSaysWhy() {
        assertEquals(MediaActionFailure.TOO_LARGE, FailureDetails(protocolKind = NetworkProtocolFailureKind.BODY_TOO_LARGE).mediaActionFailure())
        assertEquals(MediaActionFailure.GONE, FailureDetails(httpStatusCode = 404).mediaActionFailure())
        assertEquals(MediaActionFailure.GONE, FailureDetails(httpStatusCode = 410).mediaActionFailure())
        assertEquals(MediaActionFailure.STORAGE_FULL, FailureDetails(localKind = LocalFailureKind.STORAGE).mediaActionFailure())
        assertEquals(MediaActionFailure.NO_CONNECTION, FailureDetails(transportKind = NetworkTransportFailureKind.DNS).mediaActionFailure())
        assertEquals(MediaActionFailure.OTHER, FailureDetails(httpStatusCode = 500).mediaActionFailure())
        val full = IOException(android.system.ErrnoException("write", android.system.OsConstants.ENOSPC))
        assertTrue(full.isNoSpaceLeft())
        assertTrue("wrapped once more", RuntimeException(full).isNoSpaceLeft())
        assertFalse(IOException(android.system.ErrnoException("write", android.system.OsConstants.EIO)).isNoSpaceLeft())
        assertFalse(IOException("no space left").isNoSpaceLeft())
    }

    /** REFINE03_A_NOTIFICATION_MARKS_ITS_ITEM_READ_V1 */
    @Test
    fun markAsReadFromANotificationIsSentOnceAndReadBack() = runBlocking {
        val unread = item("t4_one", unread = true)
        val applied = Writer(
            AuthInboxReadMutationResult.Applied(
                AuthenticatedRedditInboxSnapshot(items = listOf(unread.copy(unread = false)), nextCursor = null, locallySeenIds = emptySet()),
            ),
        )
        assertEquals(InboxMarkReadOutcome.READ, markNotifiedItemRead("reddit:a", "t4_one", Loader(unread), applied))
        assertEquals(1, applied.calls)

        // The answer never came: Reddit's inbox says the item is read, and nothing is sent again.
        val lost = Writer(AuthInboxReadMutationResult.Failed(AuthenticatedRedditInboxFailureKind.TRANSPORT, retryable = true))
        val readBack = Loader(unread, afterSync = item("t4_one", unread = false))
        assertEquals(InboxMarkReadOutcome.READ, markNotifiedItemRead("reddit:a", "t4_one", readBack, lost))
        assertEquals(1, lost.calls)
        assertEquals(1, readBack.syncCalls)

        val stillUnread = Loader(unread, afterSync = unread)
        val lostAgain = Writer(
            AuthInboxReadMutationResult.Failed(
                AuthenticatedRedditInboxFailureKind.HTTP,
                retryable = true,
                details = FailureDetails(httpStatusCode = 502),
            ),
        )
        assertEquals(InboxMarkReadOutcome.UNKNOWN_READ_BACK, markNotifiedItemRead("reddit:a", "t4_one", stillUnread, lostAgain))
        assertEquals(1, lostAgain.calls)

        val refused = Writer(
            AuthInboxReadMutationResult.Failed(
                AuthenticatedRedditInboxFailureKind.HTTP,
                retryable = false,
                details = FailureDetails(httpStatusCode = 403),
            ),
        )
        val noReadBack = Loader(unread)
        assertEquals(InboxMarkReadOutcome.NOT_READ, markNotifiedItemRead("reddit:a", "t4_one", noReadBack, refused))
        assertEquals("a refusal is not read back", 0, noReadBack.syncCalls)

        val alreadyRead = Writer(AuthInboxReadMutationResult.AuthorizationRequired)
        assertEquals(InboxMarkReadOutcome.READ, markNotifiedItemRead("reddit:a", "t4_one", Loader(item("t4_one", unread = false)), alreadyRead))
        assertEquals("a read item is not sent", 0, alreadyRead.calls)
    }

    /** REFINE03_A_WATCHED_COMMUNITY_IS_TURNED_OFF_FROM_ITS_NOTIFICATION_V1 */
    @Test
    fun turnOffFromANotificationRemovesOnlyThatCommunity() {
        val account = "reddit:redreader_compatibility:t2_watcher"
        SealedKeysPreferences.of(context).edit {
            putStringSet(communityPostWatchPreferenceKey(account), setOf("android", "kotlin"))
        }
        assertTrue(stopWatchingFromNotification(context, account, "r/Android"))
        assertEquals(listOf("kotlin"), readWatchedCommunityNames(context, account))
        assertFalse("already off", stopWatchingFromNotification(context, account, "android"))
        assertTrue(stopWatchingFromNotification(context, account, "kotlin"))
        assertEquals(emptyList<String>(), readWatchedCommunityNames(context, account))
    }

    /** REFINE03_THE_POST_MENU_FILTERS_ITS_AUTHOR_DOMAIN_OR_FLAIR_V1 */
    @Test
    fun thePostMenuOffersTheAuthorALinksDomainAndTheFlair() {
        val link = post(kind = PostKind.LINK, domain = "Example.com", flair = "News")
        assertEquals(
            listOf(
                PostFilterChoice(ContentFilterType.USER, "someone"),
                PostFilterChoice(ContentFilterType.DOMAIN, "example.com"),
                PostFilterChoice(ContentFilterType.FLAIR, "News"),
            ),
            postFilterChoices(link),
        )
        val text = post(kind = PostKind.TEXT, domain = "self.test", author = "[deleted]")
        assertEquals("a text post has no domain to filter, a deleted author no name", emptyList<PostFilterChoice>(), postFilterChoices(text))
        assertEquals(
            "a picture's host is Reddit's, not the reader's to filter",
            listOf(PostFilterChoice(ContentFilterType.USER, "someone")),
            postFilterChoices(post(kind = PostKind.IMAGE, domain = "i.redd.it")),
        )
    }

    /** REFINE03_A_SHOWN_FILTERED_POST_SAYS_WHICH_FILTER_V1 */
    @Test
    fun aFilteredPostSaysWhichRuleHidesIt() {
        val filters = ContentFilters()
            .adding(ContentFilterType.USER, "someone")
            .adding(ContentFilterType.DOMAIN, "example.com")
            .addingScoped(ContentFilterType.WORD, "spoiler", "r/test")
        assertEquals(ContentFilterReason(ContentFilterType.USER, "someone"), filters.reasonFor(post()))
        assertEquals(
            ContentFilterReason(ContentFilterType.DOMAIN, "example.com"),
            filters.reasonFor(post(author = "other", kind = PostKind.LINK, domain = "example.com")),
        )
        assertEquals(
            ContentFilterReason(ContentFilterType.WORD, "spoiler", "test"),
            filters.reasonFor(post(author = "other", title = "A spoiler here")),
        )
        assertNull(filters.reasonFor(post(author = "other")))
        val community = ContentFilters().adding(ContentFilterType.COMMUNITY, "test")
        assertEquals(ContentFilterReason(ContentFilterType.COMMUNITY, "test"), community.reasonFor(post()))
        assertNull("not on the community's own page", community.reasonFor(post(), onCommunityPage = "test"))
        // Every post hides() hides has a reason, and no other.
        listOf(post(), post(author = "other"), post(author = "other", kind = PostKind.LINK, domain = "example.com")).forEach { candidate ->
            assertEquals(filters.hides(candidate), filters.reasonFor(candidate) != null)
        }
        // Seen on the phone: the stored rule is lower case, the line names it as the post writes it.
        val written = post(author = "PZY__")
        val reason = ContentFilters().adding(ContentFilterType.USER, "PZY__").reasonFor(written)!!
        assertEquals("pzy__", reason.value)
        assertEquals("PZY__", reason.asWrittenIn(written).value)
        assertEquals("PZY__", postFilterChoices(written).first().shown)
        assertEquals("another post's rule stays as stored", reason, reason.asWrittenIn(post(author = "other")))
    }

    /** REFINE03_THE_MODERATE_SHEET_BANS_OR_MUTES_THE_AUTHOR_V1 */
    @Test
    fun theModerateSheetNamesOnlyARealAuthor() {
        assertEquals("someone", moderatorSheetAuthor("u/someone"))
        assertEquals("Some_One-2", moderatorSheetAuthor(" Some_One-2 "))
        assertNull(moderatorSheetAuthor("[deleted]"))
        assertNull(moderatorSheetAuthor(""))
        assertNull(moderatorSheetAuthor(null))
        assertNull(moderatorSheetAuthor("not a name"))
        // Seen on the phone: the reader was offered a ban of themselves on their own post.
        assertNull(moderatorSheetAuthor("brealorg", readerName = "Brealorg"))
        assertNull(moderatorSheetAuthor("u/brealorg", readerName = "u/brealorg"))
        assertEquals("someone", moderatorSheetAuthor("someone", readerName = "brealorg"))
    }

    /** REFINE03_A_SAVED_COPY_CAN_BE_OPENED_ON_PURPOSE_V1 */
    @Test
    fun aChosenCopyStaysUntilShowLatest() {
        val feed = io.github.brealorg.subshell.data.RepositoryQueryKey("feed:test")
        val copy = OfflineCopyShown(listOf(post()), savedAtEpochMillis = 10L, afterTheFeed = true)
        OfflineCopiesShown.choose("reddit:a", "r:test", copy)
        val chosen = OfflineCopiesShown.chosen.value.getValue(OfflineCopiesShown.chosenKey("reddit:a", "r:test"))
        assertTrue(chosen.chosen)
        assertFalse("a chosen copy is the list, not after it", chosen.afterTheFeed)
        assertTrue("starts at the top", OfflineCopiesShown.startsAtTheTop(feed, chosen))
        assertFalse("once", OfflineCopiesShown.startsAtTheTop(feed, chosen))

        OfflineCopiesShown.hide(feed)
        assertTrue("a read that reached Reddit leaves it", OfflineCopiesShown.chosenKey("reddit:a", "r:test") in OfflineCopiesShown.chosen.value)
        assertTrue("another account has none", OfflineCopiesShown.chosenKey("reddit:b", "r:test") !in OfflineCopiesShown.chosen.value)

        OfflineCopiesShown.leaveChosen("reddit:a", "r:test")
        assertTrue(OfflineCopiesShown.chosen.value.isEmpty())
        OfflineCopiesShown.choose("reddit:a", "r:test", copy)
        assertTrue("opened again, it starts at the top again", OfflineCopiesShown.startsAtTheTop(feed, chosen))
    }

    /** REFINE03_A_COMMUNITY_OR_CUSTOM_FEED_IS_SAVED_FROM_ITS_MENU_V1 */
    @Test
    fun aSaveByHandReadsACommunityOrACustomFeed() {
        val (communityTarget, communitySource) = requireNotNull(
            offlineSaveTargetOf(Data.Builder().putString("source_kind", "COMMUNITY").putString("source_id", "android").build()),
        )
        assertEquals("android", communityTarget.communityName)
        assertEquals(OfflineSourceKind.COMMUNITY, communitySource.kind)
        assertFalse(communitySource.everyNight)

        val (feedTarget, feedSource) = requireNotNull(
            offlineSaveTargetOf(
                Data.Builder().putString("source_kind", "CUSTOM_FEED").putString("source_id", "/user/me/m/news")
                    .putString("source_label", "News").build(),
            ),
        )
        assertEquals("/user/me/m/news", feedTarget.customFeedPath)
        assertEquals("News", feedSource.label)

        val (mainTarget, mainSource) = requireNotNull(offlineSaveTargetOf(Data.Builder().putString("feed", "POPULAR").build()))
        assertEquals(io.github.brealorg.subshell.data.RedditMainFeed.POPULAR, mainTarget.mainFeed)
        assertEquals(OfflineSourceKind.MAIN_FEED, mainSource.kind)
        assertNull("an input this version does not know saves nothing", offlineSaveTargetOf(Data.Builder().build()))
    }

    /** REFINE03_PRIVATE_NOTES_ARE_LISTED_IN_THE_LIBRARY_V1 */
    @Test
    fun privateNotesAreFoundByNameLabelOrNote() {
        val tags = mapOf(
            "zed" to UserTag(label = "Mod", note = "helpful with flair"),
            "Alice" to UserTag(label = "", note = "met at the meetup"),
            "bob" to UserTag(label = "Troll"),
            // The search field (and the search) starts at six notes.
            "n1" to UserTag(label = "x"),
            "n2" to UserTag(label = "x"),
            "n3" to UserTag(label = "x"),
        )
        assertEquals(listOf("Alice", "bob", "n1", "n2", "n3", "zed"), privateNotesMatching(tags, "").map { it.first })
        assertEquals(listOf("zed"), privateNotesMatching(tags, "flair").map { it.first })
        assertEquals(listOf("bob"), privateNotesMatching(tags, "troll").map { it.first })
        assertEquals(listOf("Alice"), privateNotesMatching(tags, "u/ali meetup").map { it.first })
        assertTrue(privateNotesMatching(tags, "nobody").isEmpty())
    }

    private fun post(
        author: String = "someone",
        title: String = "A post",
        kind: PostKind = PostKind.TEXT,
        domain: String? = null,
        flair: String? = null,
    ) = Post(
        id = "p1",
        community = "r/test",
        author = author,
        age = "1h",
        title = title,
        score = 1,
        comments = 0,
        kind = kind,
        domain = domain,
        flair = flair,
    )

    private fun item(id: String, unread: Boolean) = InboxItem(
        id = id,
        kind = ActivityKind.MESSAGE,
        title = "title",
        sender = "someone",
        age = "1h",
        preview = "preview",
        unread = unread,
    )

    private class Loader(private val stored: InboxItem, private val afterSync: InboxItem? = null) : AuthenticatedRedditInboxLoader {
        var syncCalls = 0

        override fun observe(accountStableId: String): Flow<AuthenticatedRedditInboxSnapshot> = emptyFlow()
        override suspend fun cached(accountStableId: String) = loaded(stored)
        override suspend fun synchronize(accountStableId: String): AuthenticatedRedditInboxResult {
            syncCalls++
            return afterSync?.let(::loaded) ?: AuthenticatedRedditInboxResult.NotCached
        }
        override suspend fun append(accountStableId: String, after: String) = AuthenticatedRedditInboxResult.NotCached
        override suspend fun resolveTargetPost(accountStableId: String, postId: String) =
            AuthenticatedRedditInboxTargetResult.NotFound

        private fun loaded(item: InboxItem) = AuthenticatedRedditInboxResult.Loaded(
            snapshot = AuthenticatedRedditInboxSnapshot(items = listOf(item), nextCursor = null, locallySeenIds = emptySet()),
            fromCache = true,
        )
    }

    private class Writer(private val result: AuthInboxReadMutationResult) : AuthInboxReadMutationWriter {
        var calls = 0

        override suspend fun markRead(accountStableId: String, item: InboxItem): AuthInboxReadMutationResult {
            calls++
            return result
        }
    }
}
