package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.account.UserFlairFailureKind
import io.github.brealorg.subshell.data.account.UserFlairMutationRequest
import io.github.brealorg.subshell.data.account.UserFlairUiState
import io.github.brealorg.subshell.data.account.normalizeUserFlairCommunity
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditUserFlairLoadResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditUserFlairManager
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditUserFlairMutationResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// USERFLAIR01A1_TRANSIENT_ACCOUNT_COMMUNITY_PINNED_COORDINATOR_V1
internal class UserFlairCoordinator(
    private val manager: AuthenticatedRedditUserFlairManager?,
    private val activeAccountStableId: () -> String?,
) {
    private val mutableUiState = MutableStateFlow(UserFlairUiState())
    val uiState: StateFlow<UserFlairUiState> = mutableUiState.asStateFlow()
    private val mutationMutex = Mutex()
    private var target: Pair<String, String>? = null

    suspend fun load(accountStableId: String, rawCommunityName: String, force: Boolean = false) {
        val account = accountStableId.trim()
        val community = runCatching { normalizeUserFlairCommunity(rawCommunityName) }
            .getOrElse {
                mutableUiState.value = UserFlairUiState(failureKind = UserFlairFailureKind.VALIDATION)
                return
            }
        if (activeAccountStableId()?.trim() != account) {
            mutableUiState.value = UserFlairUiState(
                accountStableId = account,
                communityName = community,
                failureKind = UserFlairFailureKind.ACCOUNT_CHANGED,
            )
            return
        }
        val current = mutableUiState.value
        val readBack = current.matches(account, community) && current.outcomeUnknown
        if (!force && !readBack && current.matches(account, community) && (current.loading || current.loaded)) return
        target = account to community
        mutableUiState.value = UserFlairUiState(
            accountStableId = account,
            communityName = community,
            snapshot = current.takeIf { it.matches(account, community) }?.snapshot,
            loading = true,
            loaded = current.matches(account, community) && current.loaded,
            contentRevision = current.contentRevision,
            completionRevision = current.completionRevision,
            outcomeUnknown = readBack,
            failureKind = UserFlairFailureKind.OUTCOME_UNKNOWN.takeIf { readBack },
        )
        val configured = manager ?: run {
            mutableUiState.value = mutableUiState.value.copy(
                loading = false,
                failureKind = UserFlairFailureKind.CONFIGURATION,
            )
            return
        }
        val result = configured.load(account, community)
        // CONC01_USER_FLAIR_RESULT_FOR_CURRENT_TARGET_V1 (OCB-449): a slow load for
        // another community or account no longer lands under the current one.
        if (target != account to community || !mutableUiState.value.matches(account, community)) return
        when (result) {
            is AuthenticatedRedditUserFlairLoadResult.Loaded ->
                mutableUiState.value = mutableUiState.value.copy(
                    snapshot = result.snapshot,
                    loading = false,
                    loaded = true,
                    authorizationRequired = false,
                    failureKind = null,
                    failureHttpStatusCode = null,
                    failureDetails = null,
                    outcomeUnknown = false,
                    contentRevision = mutableUiState.value.contentRevision + 1L,
                )
            AuthenticatedRedditUserFlairLoadResult.AuthorizationRequired ->
                mutableUiState.value = mutableUiState.value.copy(
                    loading = false,
                    authorizationRequired = true,
                    failureKind = null,
                )
            is AuthenticatedRedditUserFlairLoadResult.Failed ->
                mutableUiState.value = mutableUiState.value.copy(
                    loading = false,
                    failureKind = if (mutableUiState.value.outcomeUnknown) {
                        UserFlairFailureKind.OUTCOME_UNKNOWN
                    } else {
                        result.kind
                    },
                    failureHttpStatusCode = result.httpStatusCode,
                    failureDetails = result.details,
                )
        }
    }

    suspend fun mutate(request: UserFlairMutationRequest) {
        mutationMutex.withLock {
            val account = request.accountStableId.trim()
            val community = request.communityName
            // FLAIRAUDIT01_A_LATE_FLAIR_ANSWER_STAYS_WITH_ITS_COMMUNITY_V1: the sheet may
            // have moved to another community or account while the write was out; its
            // answer then changes nothing there and starts no load for the old target.
            fun stillShown(): Boolean =
                target == account to runCatching { normalizeUserFlairCommunity(community) }.getOrNull() &&
                    mutableUiState.value.matches(account, community)
            val configured = manager ?: run {
                if (stillShown()) {
                    mutableUiState.value = mutableUiState.value.copy(
                        failureKind = UserFlairFailureKind.CONFIGURATION,
                    )
                }
                return@withLock
            }
            if (!stillShown()) return@withLock
            // No pending mutation is stored. Authorization never replays a flair write.
            mutableUiState.value = mutableUiState.value.copy(
                mutating = true,
                authorizationRequired = false,
                failureKind = null,
            )
            val result = configured.mutate(request)
            if (!stillShown()) return@withLock
            when (result) {
                AuthenticatedRedditUserFlairMutationResult.Acknowledged -> {
                    val revision = mutableUiState.value.completionRevision + 1L
                    mutableUiState.value = mutableUiState.value.copy(
                        mutating = false,
                        completionRevision = revision,
                    )
                    load(request.accountStableId, request.communityName, force = true)
                }
                AuthenticatedRedditUserFlairMutationResult.AuthorizationRequired ->
                    mutableUiState.value = mutableUiState.value.copy(
                        mutating = false,
                        authorizationRequired = true,
                    )
                is AuthenticatedRedditUserFlairMutationResult.Failed -> {
                    val unknown = result.kind == UserFlairFailureKind.OUTCOME_UNKNOWN
                    mutableUiState.value = mutableUiState.value.copy(
                        mutating = false,
                        failureKind = result.kind,
                        failureHttpStatusCode = result.httpStatusCode,
                        failureDetails = result.details,
                        outcomeUnknown = unknown,
                    )
                    // FLAIRAUDIT01_AN_UNKNOWN_FLAIR_WRITE_IS_READ_BACK_V1: read, never resend.
                    if (unknown) load(request.accountStableId, request.communityName, force = true)
                }
            }
        }
    }

    suspend fun refreshAfterAuthorization() {
        val current = target ?: return
        load(current.first, current.second, force = true)
    }
}
