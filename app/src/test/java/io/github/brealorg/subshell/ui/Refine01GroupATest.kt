package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.communityposts.CommunityActivityEntry
import io.github.brealorg.subshell.communityposts.CommunityStream
import io.github.brealorg.subshell.data.FakeSubshellRepository
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.RedditModmailConversation
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.offline.OFFLINE_SAVE_BACKOFF_MINUTES
import io.github.brealorg.subshell.offline.OfflineProblem
import io.github.brealorg.subshell.offline.OfflineSourceRun
import io.github.brealorg.subshell.ui.components.InboxModmailConversationRow
import io.github.brealorg.subshell.ui.screens.communityActivityEntryText
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import io.github.brealorg.subshell.widget.PostsWidgetSource
import org.junit.After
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

/** REFINE01 group A: small rough edges in features that are there. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Refine01GroupATest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After
    fun tearDown() {
        SealedKeysPreferences.of(context).edit().remove(SubshellSettings.SUBREDDIT_LABEL_STYLE).commit()
    }

    /** REFINE01_A_FULL_LIST_SAYS_WHICH_SEARCH_WENT_V1 */
    @Test
    fun theSearchAFullListPushesOutIsNamed() {
        val stored = mutableMapOf<String, List<SavedSearch>>()
        val state = SubshellState(
            repository = FakeSubshellRepository(),
            initialAccountSessions = listOf(
                AccountSessionSummary("reddit:me", "me", AccountSessionSource.AUTHENTICATED, AccountSessionState.CONNECTED, "Reddit"),
            ),
            initialActiveAccountId = "reddit:me",
            initialSavedSearchesEnabled = true,
            loadSavedSearches = { id -> stored[id].orEmpty() },
            persistSavedSearches = { id, searches -> stored[id] = searches },
        )
        val searches = (1..SAVED_SEARCHES_PER_ACCOUNT).map { SavedSearch("q$it", SearchScope.POSTS, SearchArea.ALL_SUBSHELL) }
        searches.forEach { assertNull(state.saveSearch(it)) }
        assertNull("saving one already there pushes nothing out", state.saveSearch(searches.first()))

        val dropped = state.saveSearch(SavedSearch("one more", SearchScope.POSTS, SearchArea.ALL_SUBSHELL))
        assertEquals("q2", dropped?.query)
        assertEquals(SAVED_SEARCHES_PER_ACCOUNT, state.savedSearches.size)
    }

    /** REFINE01_A_REFUSED_SAVE_TRIES_AGAIN_AFTER_THE_RATE_WINDOW_V1 */
    @Test
    fun anOfflineSaveTriesAgainAfterAnOutageAndOutsideTheRateWindow() {
        assertTrue(OfflineSourceRun(problem = OfflineProblem.REDDIT).retryable)
        assertTrue(OfflineSourceRun(problem = OfflineProblem.RATE_LIMIT).retryable)
        assertFalse(OfflineSourceRun(problem = OfflineProblem.SIGN_IN).retryable)
        assertFalse(OfflineSourceRun(problem = OfflineProblem.NOT_AVAILABLE).retryable)
        assertTrue("first retry after Reddit's 600 s window", OFFLINE_SAVE_BACKOFF_MINUTES * 60 >= 600)
    }

    /** REFINE01_THE_LABEL_STYLE_IS_FOLLOWED_OUTSIDE_THE_SCREENS_V1 */
    @Test
    fun theWidgetAndFollowedRowsWriteCommunitiesTheReadersWay() {
        assertEquals("r/space", PostsWidgetSource("space").label(context))
        SealedKeysPreferences.of(context).edit().putString(SubshellSettings.SUBREDDIT_LABEL_STYLE, SubredditLabelStyle.PLAIN.name).commit()
        assertEquals("space", PostsWidgetSource("space").label(context))
        assertEquals("/u/someone", communityLabelIn(SubredditLabelStyle.CLASSIC, "u_someone"))

        val followed = CommunityActivityEntry(
            stream = CommunityStream.FOLLOWED,
            community = "space",
            thingId = "followed:p1",
            postId = "p1",
            title = "A post",
            author = "writer",
            foundAtEpochMillis = 1L,
        )
        var text = ""
        composeRule.setContent { text = communityActivityEntryText(followed, communityLabel = { communityLabelIn(SubredditLabelStyle.CLASSIC, it) }) }
        composeRule.waitForIdle()
        assertEquals("/r/space", text)
    }

    /** REFINE01_MODMAIL_LABELS_ARE_TRANSLATED_V1 */
    @Test
    @Config(qualifiers = "nb-w411dp-h891dp")
    fun modmailLabelsAreInTheAppsLanguage() {
        composeRule.setContent {
            SubshellTheme {
                InboxModmailConversationRow(
                    conversation = RedditModmailConversation(
                        id = "c1",
                        communityName = "subshell",
                        subject = "Hei",
                        participantName = "someone",
                        preview = "tekst",
                        lastUpdatedEpochSeconds = null,
                        unread = false,
                        isInternal = true,
                        messageCount = 1,
                        highlighted = true,
                    ),
                    onOpen = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(1, composeRule.onAllNodesWithText("· Intern · Uthevet", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Internal", substring = true).fetchSemanticsNodes().size)
    }
}
