package io.github.brealorg.subshell.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.PostSavePhase
import io.github.brealorg.subshell.data.account.PostSaveRequest
import io.github.brealorg.subshell.data.account.PostSaveUiState
import io.github.brealorg.subshell.data.account.RedditSavedHistoryUiItem
import io.github.brealorg.subshell.media.VideoClipUnavailableException
import io.github.brealorg.subshell.media.VideoProviderHttpException
import io.github.brealorg.subshell.media.VideoProviderOffException
import io.github.brealorg.subshell.offline.OfflineCopyShown
import io.github.brealorg.subshell.offline.communityOfflineSource
import io.github.brealorg.subshell.offline.offlineSourceSaveWork
import io.github.brealorg.subshell.offline.standsInTheFeedsPlace
import io.github.brealorg.subshell.ui.screens.privateNotesMatching
import io.github.brealorg.subshell.update.UPDATE_INSTALL_SEAL_EXTRA
import io.github.brealorg.subshell.update.UpdateInstallResultReceiver
import io.github.brealorg.subshell.update.UpdateStateStore
import io.github.brealorg.subshell.update.updateInstallSeal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The review of everything since 1.0.13 (`e1e52e62..0def73d1`): the findings that need no screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReviewSince113Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private val account = AccountSessionSummary(
        stableId = "reddit:saver",
        username = "saver",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )

    private fun savedItem(id: String) =
        RedditSavedHistoryUiItem.PostItem("t3_$id", SampleData.posts.first().copy(id = id, saved = true))

    private fun signedIn(): Pair<SubshellState, MutableList<PostSaveRequest>> {
        val requests = mutableListOf<PostSaveRequest>()
        val state = SubshellState(initialAccountSessions = listOf(account), initialActiveAccountId = account.stableId)
        state.setAuthenticatedPostSaveRequester { requests += it }
        return state to requests
    }

    private fun SubshellState.settled(request: PostSaveRequest) = synchronizePostSaveState(
        PostSaveUiState(
            phase = PostSavePhase.SUCCEEDED,
            accountStableId = request.accountStableId,
            postFullname = request.postFullname,
            saved = request.saved,
        ),
    )

    /** SAVEDREVIEW01_EVERY_ITEM_OF_A_BULK_UNSAVE_IS_SENT_V1 */
    @Test
    fun aBulkUnsaveSendsEveryItemOneAfterAnother() {
        val (state, requests) = signedIn()
        state.setSavedTogether(listOf(savedItem("a1"), savedItem("b2"), savedItem("c3")), saved = false)
        assertEquals("one write at a time", listOf("t3_a1"), requests.map { it.postFullname })

        state.settled(requests.last())
        state.settled(requests.last())
        state.settled(requests.last())

        assertEquals(listOf("t3_a1", "t3_b2", "t3_c3"), requests.map { it.postFullname })
        assertTrue(requests.none { it.saved })

        // Undo saves them again, every one.
        state.setSavedTogether(listOf(savedItem("a1"), savedItem("b2"), savedItem("c3")).map { item ->
            item.copy(post = item.post.copy(saved = false))
        }, saved = true)
        repeat(3) { state.settled(requests.last()) }
        assertEquals(listOf("t3_a1", "t3_b2", "t3_c3"), requests.drop(3).map { it.postFullname })
        assertTrue(requests.drop(3).all { it.saved })
    }

    @Test
    fun anotherAccountDropsWhatWaits() {
        val other = account.copy(stableId = "reddit:other", username = "other")
        val requests = mutableListOf<PostSaveRequest>()
        val state = SubshellState(initialAccountSessions = listOf(account, other), initialActiveAccountId = account.stableId)
        state.setAuthenticatedPostSaveRequester { requests += it }
        state.setSavedTogether(listOf(savedItem("a1"), savedItem("b2")), saved = false)
        state.switchAccount(other.stableId)
        state.synchronizePostSaveState(PostSaveUiState())
        assertEquals(listOf("t3_a1"), requests.map { it.postFullname })
    }

    /** SAVEDREVIEW01_A_SINGLE_SAVE_IS_NEVER_TAKEN_FOR_A_BULK_ONE_V1 */
    @Test
    fun aSaveOnItsOwnIsNotTakenForPartOfTheBulk() {
        val (state, requests) = signedIn()
        val item = savedItem("a1")
        state.setSavedTogether(listOf(item), saved = false)
        assertTrue("t3_a1" in state.savedBulkChange)
        state.settled(requests.last())

        state.toggleSaved(item.post.copy(saved = false))
        assertFalse("its notice is shown", "t3_a1" in state.savedBulkChange)
    }

    /** RECENTSREVIEW01_UNDO_KEEPS_WHAT_CAME_SINCE_V1 */
    @Test
    fun undoInTheRecentsKeepsWhatCameSince() {
        val state = SubshellState(loadSearchHistory = { listOf("cats", "dogs") }, persistSearchHistory = { _, _ -> })
        val searches = state.recentSearches.toList()
        state.removeRecentSearch("cats")
        state.updateSearchQuery("birds")
        val _ = state.submitSearch()
        state.restoreRecentSearches(searches)
        assertEquals(listOf("birds", "cats", "dogs"), state.recentSearches.toList())

        state.recordSearchSelection(SearchIndexKind.USER, "spez", "spez")
        val people = state.searchIndexEntries.toList()
        state.clearSearchIndex(SearchIndexKind.USER)
        state.recordSearchSelection(SearchIndexKind.COMMUNITY, "android", "android")
        state.restoreSearchIndex(people)
        assertEquals(setOf("spez", "android"), state.searchIndexEntries.map { it.key }.toSet())
    }

    /** OFFLINEREVIEW02_A_SAVE_BY_HAND_LEAVES_THE_OTHERS_RUNNING_V1 */
    @Test
    fun eachSourceSavesAsItsOwnWork() {
        val a = offlineSourceSaveWork("reddit:me", communityOfflineSource("android"))
        val b = offlineSourceSaveWork("reddit:me", communityOfflineSource("pixel"))
        assertNotEquals(a, b)
        assertEquals(a, offlineSourceSaveWork("reddit:me", communityOfflineSource("android")))
    }

    /** OFFLINEREVIEW02_A_COPY_IN_THE_FEEDS_PLACE_LOADS_NO_LIVE_PAGES_V1 */
    @Test
    fun aCopyInTheFeedsPlaceStopsLivePaging() {
        val posts = SampleData.posts.take(1)
        assertTrue(OfflineCopyShown(posts, 1L, afterTheFeed = false, chosen = true).standsInTheFeedsPlace)
        assertTrue(OfflineCopyShown(posts, 1L, afterTheFeed = false).standsInTheFeedsPlace)
        assertFalse(OfflineCopyShown(posts, 1L, afterTheFeed = true).standsInTheFeedsPlace)
        assertFalse((null as OfflineCopyShown?).standsInTheFeedsPlace)
    }

    /** MEDIAREVIEW01_A_REDGIFS_LOOKUP_SAYS_WHY_IT_FAILED_V1 */
    @Test
    fun aRedGifsLookupSaysWhyItFailed() {
        assertEquals(MediaActionFailure.GONE, redGifsResolveFailure(VideoClipUnavailableException()))
        assertEquals(MediaActionFailure.GONE, redGifsResolveFailure(VideoProviderHttpException(410)))
        assertEquals(MediaActionFailure.OTHER, redGifsResolveFailure(VideoProviderHttpException(500)))
        assertEquals(MediaActionFailure.OTHER, redGifsResolveFailure(VideoProviderOffException()))
        assertEquals(MediaActionFailure.NO_CONNECTION, redGifsResolveFailure(java.net.UnknownHostException("api.redgifs.com")))
    }

    /** UPDATEREVIEW01_A_FAILED_SELF_INSTALL_LEAVES_NO_MARK_V1 */
    @Test
    fun aDeclinedSelfInstallLeavesNoMark() {
        val store = UpdateStateStore(context)
        store.recordSelfInstallCommitted(System.currentTimeMillis())
        UpdateInstallResultReceiver().onReceive(
            context,
            Intent()
                .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, 41)
                .putExtra(UPDATE_INSTALL_SEAL_EXTRA, updateInstallSeal(context, 41)),
        )
        assertFalse("a later install from elsewhere says nothing", store.takeSelfInstallCommitted(System.currentTimeMillis()))

        store.recordSelfInstallCommitted(System.currentTimeMillis())
        UpdateInstallResultReceiver().onReceive(
            context,
            Intent()
                .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, 42)
                .putExtra(UPDATE_INSTALL_SEAL_EXTRA, updateInstallSeal(context, 42)),
        )
        assertTrue(store.takeSelfInstallCommitted(System.currentTimeMillis()))
    }

    /** NOTESREVIEW01_NO_FIELD_NO_SEARCH_V1 */
    @Test
    fun withoutTheSearchFieldNoSearchFilters() {
        val five = (1..5).associate { "user$it" to UserTag(label = "x") }
        assertEquals(5, privateNotesMatching(five, "bob").size)
        val six = five + ("bob" to UserTag(label = "x"))
        assertEquals(listOf("bob"), privateNotesMatching(six, "bob").map { it.first })
    }
}
