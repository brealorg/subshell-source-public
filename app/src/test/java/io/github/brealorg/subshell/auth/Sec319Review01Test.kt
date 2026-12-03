package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.network.reddit.NewestPost
import io.github.brealorg.subshell.data.network.reddit.RandomCommunityCandidate
import io.github.brealorg.subshell.data.network.reddit.RandomCommunityRead
import io.github.brealorg.subshell.model.CommunityDiscoverySort
import io.github.brealorg.subshell.model.RandomCommunityKind
import io.github.brealorg.subshell.model.RandomCommunityPick
import io.github.brealorg.subshell.ui.SubshellState
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * SEC319REVIEW01 (review of #319, 2026-12-01): a rate limit is not "Reddit offers none", the
 * pick history stays off the caller's thread, a late prefill leaves the active account's pool and
 * "Another one" belongs only to the page Random opened.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Sec319Review01Test {
    private val now = 2_000_000_000L
    private val a = "reddit:a"
    private val b = "reddit:b"

    private class MemoryHistory : RandomCommunityHistory {
        val picks = HashMap<String, MutableList<String>>()
        val threads = mutableListOf<String>()
        override fun recent(account: String): List<String> {
            threads += Thread.currentThread().name
            return picks[account].orEmpty()
        }
        override fun add(account: String, community: String) {
            threads += Thread.currentThread().name
            picks.getOrPut(account) { mutableListOf() } += community
        }
    }

    private class Source(
        private val newest: NewestPost,
        private val listing: () -> RandomCommunityRead = {
            RandomCommunityRead.Read(List(20) { RandomCommunityCandidate("c$it", nsfw = true, needsCheck = true) })
        },
    ) : RandomCommunitySource {
        var reads = 0
        var checks = 0
        private fun read(): RandomCommunityRead = listing().also { reads += 1 }
        override suspend fun search(account: String, query: String, sort: CommunityDiscoverySort, includeOver18: Boolean) = read()
        override suspend fun recentPostCommunities(account: String) = read()
        override suspend fun newCommunities(account: String, includeOver18: Boolean) = read()
        override suspend fun newestPost(account: String, community: String): NewestPost {
            checks += 1
            return newest
        }
    }

    private fun picker(source: RandomCommunitySource, history: RandomCommunityHistory = MemoryHistory()) =
        RandomCommunityPicker(source, history, Random(3), nowEpochSeconds = { now })

    @Test
    fun aRateLimitedCheckFailsThePickAndStopsAskingReddit() = runBlocking {
        val source = Source(newest = NewestPost.Failed(rateLimited = true))
        val pick = picker(source).pick(a, RandomCommunityKind.NSFW, { false }, { false })
        assertEquals(RandomCommunityPick.Failed, pick)
        assertEquals("one listing read, no further refills", 1, source.reads)
        assertEquals(1, source.checks)
    }

    @Test
    fun aRateLimitedListingFailsThePickAndStopsAskingReddit() = runBlocking {
        val source = Source(newest = NewestPost.At(now), listing = { RandomCommunityRead.Failed(rateLimited = true) })
        val pick = picker(source).pick(a, RandomCommunityKind.NSFW, { false }, { false })
        assertEquals(RandomCommunityPick.Failed, pick)
        assertEquals(1, source.reads)
    }

    @Test
    fun aRefillWhoseEveryCheckFailedIsNotNoneOffered() = runBlocking {
        val source = Source(newest = NewestPost.Failed(rateLimited = false))
        val pick = picker(source).pick(a, RandomCommunityKind.NSFW, { false }, { false })
        assertEquals(RandomCommunityPick.Failed, pick)
    }

    @Test
    fun thePickHistoryIsReadAndWrittenOnItsOwnThread() = runBlocking {
        val history = MemoryHistory()
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "history-thread") }
        try {
            val picker = RandomCommunityPicker(
                Source(newest = NewestPost.At(now - 60)),
                history,
                Random(3),
                nowEpochSeconds = { now },
                historyContext = executor.asCoroutineDispatcher(),
            )
            val pick = picker.pick(a, RandomCommunityKind.NSFW, { false }, { false })
            assertTrue(pick is RandomCommunityPick.Found)
            assertTrue(history.threads.isNotEmpty())
            assertTrue(history.threads.toString(), history.threads.all { it.startsWith("history-thread") })
        } finally {
            executor.shutdown()
        }
    }

    @Test
    fun aLatePrefillForThePreviousAccountLeavesTheActivePool() = runBlocking {
        var active = b
        val source = Source(newest = NewestPost.At(now - 60))
        val coordinator = CommunityAccessCoordinator(null, source, MemoryHistory()) { active }
        coordinator.prefillRandomCommunity(b, RandomCommunityKind.NSFW) { false }
        val readsAfterPrefill = source.reads
        coordinator.prefillRandomCommunity(a, RandomCommunityKind.NSFW) { false }

        val pick = coordinator.randomCommunity(b, RandomCommunityKind.NSFW) { false }

        assertTrue(pick is RandomCommunityPick.Found)
        assertEquals("the pool B filled was still there", readsAfterPrefill, source.reads)
    }

    @Test
    fun anotherOneBelongsOnlyToThePageRandomOpened() {
        val state = SubshellState(initialInteractionSideConfigured = true)
        state.openRandomCommunity("foo", RandomCommunityKind.SFW)
        assertEquals(RandomCommunityKind.SFW, state.randomKindOfCurrentCommunity())

        state.navigateBack()
        state.openSubreddit("foo")
        assertNull("opened by the reader, not by Random", state.randomKindOfCurrentCommunity())
    }
}
