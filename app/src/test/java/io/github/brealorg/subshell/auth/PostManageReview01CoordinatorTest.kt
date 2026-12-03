package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.account.AccountSessionDirectory
import io.github.brealorg.subshell.data.account.AccountSessionDirectorySnapshot
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.account.AccountSessionState
import io.github.brealorg.subshell.data.account.AccountSessionSummary
import io.github.brealorg.subshell.data.account.PostManageMutationRequest
import io.github.brealorg.subshell.data.account.PostManageOperation
import io.github.brealorg.subshell.data.account.PostManagePhase
import io.github.brealorg.subshell.data.account.PostManageSnapshot
import io.github.brealorg.subshell.data.account.PostManageTarget
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManageFailureKind
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManageLoadResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManageMutationResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedPostManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * POSTMANAGEREVIEW01 (review of Manage post, 2026-12-02): an unclear 5xx answer is read
 * back before it is called a failure, and a saved change shows what Reddit stored.
 */
class PostManageReview01CoordinatorTest {
    private val account = AccountSessionSummary(
        stableId = "reddit:me",
        username = "me",
        source = AccountSessionSource.AUTHENTICATED,
        state = AccountSessionState.CONNECTED,
        providerLabel = "Reddit",
    )
    private val target = PostManageTarget(account.stableId, "t3_abc", "me", "kotlin")
    private val before = PostManageSnapshot(
        postFullname = "t3_abc",
        author = "me",
        community = "kotlin",
        flairOptionsLoaded = true,
    )

    private class Manager(
        var mutation: AuthenticatedPostManageMutationResult,
        var reddit: PostManageSnapshot,
    ) : AuthenticatedPostManager {
        var loads = 0
        override suspend fun load(target: PostManageTarget): AuthenticatedPostManageLoadResult {
            loads += 1
            return AuthenticatedPostManageLoadResult.Loaded(reddit)
        }
        override suspend fun mutate(request: PostManageMutationRequest) = mutation
    }

    private fun coordinator(manager: AuthenticatedPostManager) = PostManageCoordinator(
        manager = manager,
        accountDirectory = object : AccountSessionDirectory {
            override fun snapshot() = AccountSessionDirectorySnapshot(listOf(account), account.stableId)
            override fun selectAccount(stableId: String) = snapshot()
        },
        editCapability = null,
        editClientMode = null,
        flairCapability = null,
        flairClientMode = null,
        moderationCapability = null,
        moderationClientMode = null,
    )

    @Test
    fun aServerErrorAnswerThatWasStoredCountsAsDone() = runBlocking {
        val manager = Manager(
            mutation = AuthenticatedPostManageMutationResult.Failed(
                kind = AuthenticatedPostManageFailureKind.HTTP,
                httpStatusCode = 502,
            ),
            reddit = before,
        )
        val coordinator = coordinator(manager)
        coordinator.load(target)
        manager.reddit = before.copy(spoiler = true)

        coordinator.mutate(PostManageMutationRequest(target, PostManageOperation.SET_SPOILER, enabled = true))

        val state = coordinator.uiState.value
        assertEquals(PostManagePhase.SUCCEEDED, state.phase)
        assertTrue(state.snapshot!!.spoiler)
    }

    @Test
    fun aSavedFlairShowsTheTextRedditStored() = runBlocking {
        val manager = Manager(mutation = AuthenticatedPostManageMutationResult.Updated, reddit = before)
        val coordinator = coordinator(manager)
        coordinator.load(target)
        manager.reddit = before.copy(flairTemplateId = "tpl-1", flairText = "Help :snoo:")

        coordinator.mutate(
            PostManageMutationRequest(target, PostManageOperation.SET_FLAIR, flairTemplateId = "tpl-1", flairText = "Help  "),
        )

        val state = coordinator.uiState.value
        assertEquals(PostManagePhase.SUCCEEDED, state.phase)
        assertEquals("Help :snoo:", state.snapshot!!.flairText)
    }

    @Test
    fun aReadThatIsNotCaughtUpKeepsTheSavedChange() = runBlocking {
        val manager = Manager(mutation = AuthenticatedPostManageMutationResult.Updated, reddit = before)
        val coordinator = coordinator(manager)
        coordinator.load(target)

        coordinator.mutate(PostManageMutationRequest(target, PostManageOperation.SET_NSFW, enabled = true))

        assertTrue(coordinator.uiState.value.snapshot!!.nsfw)
    }
}
