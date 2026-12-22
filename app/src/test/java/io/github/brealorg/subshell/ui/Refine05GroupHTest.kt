package io.github.brealorg.subshell.ui

import android.app.Application
import io.github.brealorg.subshell.bestEffort
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToKeyAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.PostVoteRequest
import io.github.brealorg.subshell.data.RedditCommentSort
import io.github.brealorg.subshell.data.account.RedditCommentsUiState
import io.github.brealorg.subshell.data.account.beginSortLoad
import io.github.brealorg.subshell.data.account.withThreadPostStatus
import io.github.brealorg.subshell.data.error.FailureDetails
import io.github.brealorg.subshell.data.error.SafeFailureText
import io.github.brealorg.subshell.data.network.SubshellNetworkJson
import io.github.brealorg.subshell.data.network.reddit.RedditCommentListingDto
import io.github.brealorg.subshell.data.network.reddit.RedditThreadPostStatus
import io.github.brealorg.subshell.data.network.reddit.redditLikesVote
import io.github.brealorg.subshell.data.network.reddit.threadPostStatus
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.harness.testVideoPlaybackCoordinator
import io.github.brealorg.subshell.model.Comment
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.model.ProfileCommentFixture
import io.github.brealorg.subshell.model.ThreadPlacement

import io.github.brealorg.subshell.ui.components.FeedPostLayoutContent
import io.github.brealorg.subshell.ui.components.LocalModeratorQuickActions
import io.github.brealorg.subshell.ui.components.ModeratorQuickActionsEntryPoints
import io.github.brealorg.subshell.ui.components.dispatchCommentSwipeAction
import io.github.brealorg.subshell.ui.error.CommunityForbiddenReason
import io.github.brealorg.subshell.ui.error.ErrorActionKind
import io.github.brealorg.subshell.ui.error.communityForbiddenPresentation
import io.github.brealorg.subshell.ui.error.communityForbiddenReason
import io.github.brealorg.subshell.media.LocalVideoPlaybackCoordinator
import io.github.brealorg.subshell.ui.screens.PostScreen
import io.github.brealorg.subshell.ui.screens.ProfileComment
import io.github.brealorg.subshell.ui.screens.ThreadClosed
import io.github.brealorg.subshell.ui.screens.profileCommentVoteTarget
import io.github.brealorg.subshell.ui.screens.threadClosedReason
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** REFINE05 H (refine map 2): the owner's four choices of 2026-12-21. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Refine05GroupHTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val alice = AccountSessionSummary(
        stableId = "reddit:alice",
        username = "alice",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )

    private fun signedInState() = SubshellState(
        initialAccountSessions = listOf(alice),
        initialActiveAccountId = alice.stableId,
        initialInteractionSideConfigured = true,
    )

    private fun shown(text: String) =
        composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size

    // H4
    @Test
    fun aCommunityRedditSendsToItsSearchIsNotFound() {
        assertEquals(CommunityForbiddenReason.NOT_FOUND, communityForbiddenReason(FailureDetails(httpStatusCode = 302)))
        assertEquals(CommunityForbiddenReason.NOT_FOUND, communityForbiddenReason(FailureDetails(httpStatusCode = 404)))
        val banned = FailureDetails(httpStatusCode = 404, providerCode = SafeFailureText.fromUntrusted("banned"))
        assertEquals(CommunityForbiddenReason.BANNED, communityForbiddenReason(banned))
        assertNull(communityForbiddenReason(FailureDetails(httpStatusCode = 500)))

        val notice = communityForbiddenPresentation(CommunityForbiddenReason.NOT_FOUND, "r/qzx", showingCachedContent = false)
        assertEquals("Couldn't find r/qzx", notice.title.s)
        assertEquals("Search communities", notice.primaryAction?.label?.s)
        assertEquals(ErrorActionKind.RETRY, notice.primaryAction?.kind)
    }

    @Test
    fun searchCommunitiesSearchesEverywhereForTheName() {
        val state = signedInState()
        state.openSubreddit("qzx")
        state.searchCommunitiesFor("qzx")

        assertTrue(state.currentNavigationRoute is SubshellRoute.Search)
        assertEquals(SearchArea.ALL_SUBSHELL, state.searchArea)
        assertEquals(SearchScope.COMMUNITIES, state.searchScope)
        assertEquals("qzx", state.searchSubmittedQuery)
    }

    // H1
    private fun listings(postData: String): List<RedditCommentListingDto> = SubshellNetworkJson.providerJson.decodeFromString(
        """[{"kind":"Listing","data":{"children":[$postData]}},{"kind":"Listing","data":{"children":[]}}]""",
    )

    @Test
    fun aThreadReadSaysWhetherThePostIsLockedOrArchived() {
        val locked = listings("""{"kind":"t3","data":{"id":"abc","locked":true,"archived":false}}""")
        assertEquals(RedditThreadPostStatus(locked = true, archived = false), locked.threadPostStatus())
        val archived = listings("""{"kind":"t3","data":{"id":"abc","archived":true}}""")
        assertEquals(RedditThreadPostStatus(locked = false, archived = true), archived.threadPostStatus())
        assertNull("a read without the post knows nothing", listings("").threadPostStatus())
    }

    @Test
    fun theStatusIsKeptUntilANewReadSaysOtherwise() {
        val read = RedditCommentsUiState(accountStableId = "a", postId = "abc")
            .withThreadPostStatus(RedditThreadPostStatus(locked = true, archived = false))
        assertEquals(read, read.withThreadPostStatus(null))
        val again = read.beginSortLoad("a", "abc", RedditCommentSort.NEW)
        assertEquals(RedditThreadPostStatus(locked = true, archived = false), again.postStatus)
        assertNull("another post starts unknown", read.beginSortLoad("a", "def", RedditCommentSort.NEW).postStatus)
    }

    @Test
    fun aModeratorMayStillCommentInALockedThreadButNotInAnArchivedOne() {
        fun thread(locked: Boolean, archived: Boolean) = RedditCommentsUiState(
            accountStableId = "a",
            postId = "abc",
            postStatus = RedditThreadPostStatus(locked, archived),
        )
        assertEquals(ThreadClosed.LOCKED, threadClosedReason(thread(true, false), "a", "abc", canModerate = false))
        assertNull(threadClosedReason(thread(true, false), "a", "abc", canModerate = true))
        assertEquals(ThreadClosed.ARCHIVED, threadClosedReason(thread(false, true), "a", "abc", canModerate = true))
        assertNull("unknown offers Reply", threadClosedReason(RedditCommentsUiState(accountStableId = "a", postId = "abc"), "a", "abc", false))
        assertNull("another account's read says nothing", threadClosedReason(thread(true, false), "b", "abc", false))
    }

    private fun showThread(status: RedditThreadPostStatus?, moderator: Boolean = false) {
        ensureWorkManagerInitialized(context)
        val state = signedInState()
        val post = state.posts.first()
        val coordinator = testVideoPlaybackCoordinator(context)
        val entries = ModeratorQuickActionsEntryPoints(canModerate = { moderator }, moderate = { _, _ -> }, requestRemoval = { _, _ -> })
        composeRule.setContent {
            CompositionLocalProvider(
                LocalVideoPlaybackCoordinator provides coordinator,
                LocalModeratorQuickActions provides entries,
            ) {
                PostScreen(
                    post = post,
                    state = state,
                    onBack = {},
                    redditCommentsState = RedditCommentsUiState(
                        accountStableId = state.activeAccountId,
                        postId = post.id,
                        sort = RedditCommentSort.BEST,
                        comments = listOf(
                            Comment(id = "t1_a", author = "someone", age = "1h", body = "Body a", score = 1, depth = 0, accent = 0L),
                        ),
                        fullDiscussionLoaded = true,
                        postStatus = status,
                    ),
                )
            }
        }
        composeRule.waitForIdle()
        bestEffort {
            composeRule.onAllNodes(hasScrollToKeyAction()).onFirst().performScrollToKey("comment:t1_a")
        }
        composeRule.waitForIdle()
    }

    private fun replyButtons() = composeRule.onAllNodes(hasText("Reply"), useUnmergedTree = true)
        .fetchSemanticsNodes().size

    @Test
    fun aLockedThreadSaysSoInsteadOfOfferingReply() {
        showThread(RedditThreadPostStatus(locked = true, archived = false))
        assertEquals(0, shown("Add a comment"))
        assertEquals(1, shown("The moderators locked this thread"))
        assertEquals(1, shown("Body a"))
        assertEquals(0, replyButtons())
    }

    @Test
    fun anUnknownThreadOffersReplyAsBefore() {
        showThread(status = null)
        assertEquals(1, shown("Add a comment"))
        assertEquals(0, shown("locked this thread"))
        assertTrue(replyButtons() > 0)
    }

    @Test
    fun aModeratorSeesReplyInALockedThread() {
        showThread(RedditThreadPostStatus(locked = true, archived = false), moderator = true)
        assertEquals(1, shown("Add a comment"))
    }

    // H2
    private fun flairPost() = Post(
        id = "abc",
        title = "A question post",
        community = "kotlin",
        author = "op",
        age = "1h",
        score = 1,
        comments = 0,
        kind = PostKind.TEXT,
        flair = "Question",
    )

    private fun showCard(layout: PostLayout): SubshellState {
        ensureWorkManagerInitialized(context)
        val state = signedInState()
        val post = flairPost()
        composeRule.setContent {
            SubshellTheme {
                FeedPostLayoutContent(
                    post = post,
                    state = state,
                    layout = layout,
                    vote = 0,
                    saved = false,
                    read = false,
                    onOpen = {},
                    onComments = {},
                    onOpenCommunity = {},
                    overflowMenu = {},
                )
            }
        }
        composeRule.waitForIdle()
        return state
    }

    @Test
    fun aCompactCardShowsTheFlairAndATapSearchesIt() {
        val state = showCard(PostLayout.COMPACT)
        assertEquals(1, shown("Question"))
        composeRule.onAllNodes(hasText("Question") and hasClickAction()).onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(state.currentNavigationRoute is SubshellRoute.Search)
        assertTrue(state.searchSubmittedQuery.contains("Question"))
    }

    @Test
    fun aListRowShowsTheFlair() {
        showCard(PostLayout.LIST)
        assertEquals(1, shown("Question"))
    }

    // H3
    private val profileComment = ProfileCommentFixture(
        id = "t1_def",
        author = "someone",
        postId = "abc",
        age = "1h",
        body = "A saved comment",
        score = 4,
        placement = ThreadPlacement.TOP,
        community = "kotlin",
        postTitle = "The post",
    )

    @Test
    fun aProfileCommentCanBeSharedAndCopiedFromItsMenu() {
        val state = signedInState()
        composeRule.setContent {
            SubshellTheme { ProfileComment(comment = profileComment, relatedPost = null, state = state, onOpen = null) }
        }
        composeRule.onAllNodes(hasContentDescription("Comment options")).onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, shown("Share comment"))
        composeRule.onAllNodesWithText("Copy…").onFirst().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals("the copy sheet offers the comment's link", 1, shown("Copy link to comment"))
    }

    @Test
    fun aSwipeVoteOnAProfileCommentNamesItsPostAndShowsTheVote() {
        val state = signedInState()
        val sent = mutableListOf<PostVoteRequest>()
        state.setAuthenticatedPostVoteRequester { sent += it }
        composeRule.setContent {
            SubshellTheme { ProfileComment(comment = profileComment, relatedPost = null, state = state, onOpen = null) }
        }
        val target = profileCommentVoteTarget(profileComment)
        assertTrue(dispatchCommentSwipeAction(state, target, CommentSwipeAction.UPVOTE, threadPostId = profileComment.postId))
        composeRule.waitForIdle()

        assertEquals("t1_def", sent.single().postFullname)
        assertEquals("t3_abc", sent.single().threadPostFullname)
        assertEquals(1, shown("5 points"))
        assertEquals(1, composeRule.onAllNodes(hasContentDescription("You upvoted"), useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    @Test
    fun redditsLikesIsTheReadersVoteAndTheLinkNeedsNoPost() {
        assertEquals(1, redditLikesVote(true))
        assertEquals(-1, redditLikesVote(false))
        assertEquals(0, redditLikesVote(null))
        assertEquals("https://www.reddit.com/comments/abc/_/def/", canonicalRedditCommentUrl("t3_abc", "t1_def"))
        assertNull(canonicalRedditCommentUrl("", "t1_def"))
    }
}
