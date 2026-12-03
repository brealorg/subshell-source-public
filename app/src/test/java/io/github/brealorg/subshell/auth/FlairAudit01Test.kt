package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.account.UserFlairFailureKind
import io.github.brealorg.subshell.data.account.UserFlairMutationRequest
import io.github.brealorg.subshell.data.account.UserFlairSnapshot
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditUserFlairLoadResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditUserFlairManager
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditUserFlairMutationResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FLAIRAUDIT01_* (flair, user tags and polls review, 2026-12-01). */
class FlairAudit01Test {
    private class Manager(
        var mutation: AuthenticatedRedditUserFlairMutationResult = AuthenticatedRedditUserFlairMutationResult.Acknowledged,
    ) : AuthenticatedRedditUserFlairManager {
        val loads = mutableListOf<String>()
        var mutations = 0
        var current: String? = "old"
        var gate: CompletableDeferred<Unit>? = null
        var loadGate: CompletableDeferred<Unit>? = null

        override suspend fun load(accountStableId: String, rawCommunityName: String): AuthenticatedRedditUserFlairLoadResult {
            loads += rawCommunityName
            loadGate?.await()
            return AuthenticatedRedditUserFlairLoadResult.Loaded(
                UserFlairSnapshot(communityName = rawCommunityName, currentTemplateId = current),
            )
        }

        override suspend fun mutate(request: UserFlairMutationRequest): AuthenticatedRedditUserFlairMutationResult {
            mutations++
            gate?.await()
            return mutation
        }
    }

    // FLAIRAUDIT01_AN_UNKNOWN_FLAIR_WRITE_IS_READ_BACK_V1
    @Test
    fun aLostFlairAnswerIsReadBackAndHoldsApplyMeanwhile() = runBlocking {
        val manager = Manager(
            AuthenticatedRedditUserFlairMutationResult.Failed(UserFlairFailureKind.OUTCOME_UNKNOWN),
        )
        val coordinator = UserFlairCoordinator(manager, activeAccountStableId = { "acc" })
        coordinator.load("acc", "kotlin")
        manager.loads.clear()
        manager.current = "new"
        val readBack = CompletableDeferred<Unit>()
        manager.loadGate = readBack

        val write = async(Dispatchers.Unconfined) {
            coordinator.mutate(UserFlairMutationRequest("acc", "kotlin", templateId = "new"))
        }
        // While the read back is out, Apply stays off and the notice says the outcome is unknown.
        assertEquals(listOf("kotlin"), manager.loads)
        assertTrue(coordinator.uiState.value.outcomeUnknown)
        assertEquals(UserFlairFailureKind.OUTCOME_UNKNOWN, coordinator.uiState.value.failureKind)
        readBack.complete(Unit)
        write.await()

        val state = coordinator.uiState.value
        assertEquals(1, manager.mutations)
        assertFalse(state.outcomeUnknown)
        assertNull(state.failureKind)
        assertEquals("new", state.snapshot?.currentTemplateId)
    }

    // FLAIRAUDIT01_AN_UNKNOWN_FLAIR_WRITE_IS_READ_BACK_V1: a read back that fails keeps Apply off,
    // and opening the sheet again reads again.
    @Test
    fun aFailedReadBackKeepsTheWriteUnknownUntilARead() = runBlocking {
        val manager = Manager(
            AuthenticatedRedditUserFlairMutationResult.Failed(UserFlairFailureKind.OUTCOME_UNKNOWN),
        )
        val failing = object : AuthenticatedRedditUserFlairManager by manager {
            var fail = false
            override suspend fun load(accountStableId: String, rawCommunityName: String): AuthenticatedRedditUserFlairLoadResult =
                if (fail) {
                    AuthenticatedRedditUserFlairLoadResult.Failed(UserFlairFailureKind.TRANSPORT)
                } else {
                    manager.load(accountStableId, rawCommunityName)
                }
        }
        val coordinator = UserFlairCoordinator(failing, activeAccountStableId = { "acc" })
        coordinator.load("acc", "kotlin")
        failing.fail = true
        coordinator.mutate(UserFlairMutationRequest("acc", "kotlin", templateId = "new"))
        assertTrue(coordinator.uiState.value.outcomeUnknown)
        assertEquals(UserFlairFailureKind.OUTCOME_UNKNOWN, coordinator.uiState.value.failureKind)

        failing.fail = false
        manager.loads.clear()
        coordinator.load("acc", "kotlin")
        assertEquals(listOf("kotlin"), manager.loads)
        assertFalse(coordinator.uiState.value.outcomeUnknown)
        assertEquals(1, manager.mutations)
    }

    // FLAIRAUDIT01_A_LATE_FLAIR_ANSWER_STAYS_WITH_ITS_COMMUNITY_V1
    @Test
    fun aLateAnswerForAnotherCommunityLeavesTheShownOneAlone() = runBlocking {
        val manager = Manager()
        val gate = CompletableDeferred<Unit>()
        manager.gate = gate
        val coordinator = UserFlairCoordinator(manager, activeAccountStableId = { "acc" })
        coordinator.load("acc", "a")

        val write = async(Dispatchers.Unconfined) {
            coordinator.mutate(UserFlairMutationRequest("acc", "a", templateId = "x"))
        }
        coordinator.load("acc", "b")
        manager.loads.clear()
        val shown = coordinator.uiState.value
        gate.complete(Unit)
        write.await()
        yield()

        assertEquals(shown, coordinator.uiState.value)
        assertEquals("b", coordinator.uiState.value.communityName)
        assertTrue(manager.loads.isEmpty())
    }
}
