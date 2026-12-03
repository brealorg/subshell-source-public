package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.RedditAccountHistoryKind
import io.github.brealorg.subshell.data.RepositoryLoadOperation
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditAccountHistoryUpdateResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditAccountHistoryUpdater
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.RedditSavedHistoryCacheStore
import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import io.github.brealorg.subshell.data.redditAccountHistoryQueryKey
import io.github.brealorg.subshell.data.redditMixedSavedHistoryQueryKey
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SAVEDAUDIT01_* (saved items and history review, 2026-12-01). */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedAudit01Test {
    private val account = "reddit:me"
    private val user = "someone"

    // SAVEDAUDIT01_ANOTHER_TAB_LETS_A_HISTORY_LOAD_FINISH_V1
    @Test
    fun aTabChangeLetsTheOtherTabsLoadFinish() = runTest(StandardTestDispatcher()) {
        val finished = mutableListOf<RedditAccountHistoryKind>()
        val upvotedGate = CompletableDeferred<Unit>()
        val updater = object : AuthenticatedRedditAccountHistoryUpdater {
            override suspend fun synchronize(
                accountStableId: String,
                username: String,
                kind: RedditAccountHistoryKind,
                operation: RepositoryLoadOperation,
            ): AuthenticatedRedditAccountHistoryUpdateResult {
                if (kind == RedditAccountHistoryKind.UPVOTED) upvotedGate.await()
                finished += kind
                return AuthenticatedRedditAccountHistoryUpdateResult.Applied(
                    queryKey = redditAccountHistoryQueryKey(accountStableId, username, kind),
                    operation = operation,
                    networkItemCount = 1,
                    storedItemCount = 1,
                    endReached = false,
                )
            }
        }
        val coordinator = RedditAccountHistoryRequestCoordinator(scope = this, updater = updater)
        coordinator.update(account, user, RedditAccountHistoryKind.UPVOTED, RepositoryLoadOperation.REFRESH)
        runCurrent()
        coordinator.update(account, user, RedditAccountHistoryKind.DOWNVOTED, RepositoryLoadOperation.REFRESH)
        runCurrent()
        upvotedGate.complete(Unit)
        advanceUntilIdle()

        assertTrue(finished.toString(), RedditAccountHistoryKind.UPVOTED in finished)
        assertEquals(RedditAccountHistoryKind.DOWNVOTED, coordinator.uiState.value.kind)

        // Another account's load is still stopped.
        val otherGate = CompletableDeferred<Unit>()
        finished.clear()
        val second = RedditAccountHistoryRequestCoordinator(
            scope = this,
            updater = object : AuthenticatedRedditAccountHistoryUpdater {
                override suspend fun synchronize(
                    accountStableId: String,
                    username: String,
                    kind: RedditAccountHistoryKind,
                    operation: RepositoryLoadOperation,
                ): AuthenticatedRedditAccountHistoryUpdateResult {
                    if (accountStableId == account) otherGate.await()
                    finished += kind
                    return AuthenticatedRedditAccountHistoryUpdateResult.Applied(
                        redditAccountHistoryQueryKey(accountStableId, username, kind), operation, 1, 1, false,
                    )
                }
            },
        )
        second.update(account, user, RedditAccountHistoryKind.UPVOTED, RepositoryLoadOperation.REFRESH)
        runCurrent()
        second.update("reddit:other", user, RedditAccountHistoryKind.DOWNVOTED, RepositoryLoadOperation.REFRESH)
        runCurrent()
        otherGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(RedditAccountHistoryKind.DOWNVOTED), finished)
    }

    private fun item(id: String) = RedditSavedHistoryItem.PostItem(
        io.github.brealorg.subshell.model.Post(
            id = "t3_$id",
            community = "kotlin",
            author = "a",
            age = "1h",
            title = id,
            score = 1,
            comments = 0,
            kind = io.github.brealorg.subshell.model.PostKind.TEXT,
        ),
    )

    private fun store() = RedditSavedHistoryCacheStore(
        directory = Files.createTempDirectory("saved-audit").toFile(),
        seal = CachePayloadSeal.Plain,
    )

    // SAVEDAUDIT01_LOGOUT_TAKES_THE_SAVED_LIST_V1
    @Test
    fun logoutRemovesOnlyThatAccountsSavedList() {
        val store = store()
        val mine = redditMixedSavedHistoryQueryKey(account, user)
        val other = redditMixedSavedHistoryQueryKey("reddit:other", "else")
        store.replace(mine, listOf(item("a")), null)
        store.replace(other, listOf(item("b")), null)

        store.removeAccount(account)

        assertNull(store.read(mine))
        assertEquals(1, store.read(other)?.items?.size)
    }

    // SAVEDAUDIT01_A_REFRESH_KEEPS_THE_LOADED_TAIL_V1
    @Test
    fun aRefreshThatMeetsTheCachedListKeepsItsTail() {
        val store = store()
        val key = redditMixedSavedHistoryQueryKey(account, user)
        store.replace(key, (1..6).map { item("p$it") }, "t3_p6")

        val refreshed = store.refresh(key, listOf(item("new"), item("p1"), item("p2")), "t3_p2")

        assertEquals(listOf("new", "p1", "p2", "p3", "p4", "p5", "p6"), refreshed.items.map { (it as RedditSavedHistoryItem.PostItem).post.title })
        assertEquals("t3_p6", refreshed.nextCursor)

        // A page 1 that does not meet the cache replaces it.
        val replaced = store.refresh(key, listOf(item("x"), item("y")), "t3_y")
        assertEquals(2, replaced.items.size)
    }
}
