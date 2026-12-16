package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.account.ModeratorUserManagementFailureKind
import io.github.brealorg.subshell.data.account.ModeratorUserManagementFailureSection
import io.github.brealorg.subshell.data.account.RedditModeratorUserBanRequest
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditBannedUsersReader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditBannedUsersResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditModeratorUserMutationResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditModeratorUserWriter
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditMutedUsersReader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditMutedUsersResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * MODLISTREVIEW01_ONLY_A_FAILED_PAGE_STOPS_THE_PAGING_V1, through the coordinator: a list read that
 * fails marks that list's page as failed (the list waits for Retry); a read that succeeds clears it;
 * a failed ban marks no page, so the banned list keeps paging.
 */
class ReviewSince113ModListPagingTest {
    private var bannedRead: () -> AuthenticatedRedditBannedUsersResult = {
        AuthenticatedRedditBannedUsersResult.Loaded("subshell", emptyList(), null)
    }
    private var mutedRead: () -> AuthenticatedRedditMutedUsersResult = {
        AuthenticatedRedditMutedUsersResult.Loaded("subshell", emptyList(), null)
    }
    private var write: () -> AuthenticatedRedditModeratorUserMutationResult = {
        AuthenticatedRedditModeratorUserMutationResult.Acknowledged
    }

    private fun userManagement(): ModeratorUserManagementCoordinator {
        val coordinator = ModeratorUserManagementCoordinator(
            capability = null,
            reader = object : AuthenticatedRedditBannedUsersReader {
                override suspend fun load(accountStableId: String, rawCommunityName: String, after: String?, username: String?) =
                    bannedRead()
            },
            writer = object : AuthenticatedRedditModeratorUserWriter {
                override suspend fun mutate(request: RedditModeratorUserBanRequest) = write()
            },
            mutedReader = object : AuthenticatedRedditMutedUsersReader {
                override suspend fun load(accountStableId: String, rawCommunityName: String, after: String?, username: String?) =
                    mutedRead()
            },
            clientMode = null,
            activeAccountStableId = { "acct" },
            activeAccountUsername = { "me" },
        )
        coordinator.open("acct", "subshell")
        return coordinator
    }

    private fun failedBanned() = AuthenticatedRedditBannedUsersResult.Failed(
        "subshell",
        ModeratorUserManagementFailureKind.TRANSPORT,
        retryable = true,
    )

    @Test
    fun aFailedBannedReadMarksTheBannedPageAndASuccessfulOneClearsIt() = runBlocking<Unit> {
        bannedRead = ::failedBanned
        val coordinator = userManagement()

        coordinator.load("acct")
        assertEquals(ModeratorUserManagementFailureSection.BANNED, coordinator.uiState.value.failedPageSection)

        bannedRead = { AuthenticatedRedditBannedUsersResult.Loaded("subshell", emptyList(), null) }
        coordinator.load("acct", forceRefresh = true)
        assertNull(coordinator.uiState.value.failedPageSection)
    }

    @Test
    fun aFailedMutedReadMarksTheMutedPage() = runBlocking<Unit> {
        mutedRead = {
            AuthenticatedRedditMutedUsersResult.Failed(
                "subshell",
                ModeratorUserManagementFailureKind.TRANSPORT,
                retryable = true,
            )
        }
        val coordinator = userManagement()

        coordinator.loadMuted("acct")
        assertEquals(ModeratorUserManagementFailureSection.MUTED, coordinator.uiState.value.failedPageSection)
    }

    @Test
    fun aFailedBanMarksNoPage() = runBlocking<Unit> {
        write = {
            AuthenticatedRedditModeratorUserMutationResult.Failed(
                ModeratorUserManagementFailureKind.TRANSPORT,
                retryable = true,
            )
        }
        val coordinator = userManagement()
        coordinator.load("acct")

        coordinator.mutate(
            RedditModeratorUserBanRequest(
                accountStableId = "acct",
                communityName = "subshell",
                username = "target_user",
                banned = true,
            ),
        )
        assertNotNull("the ban failed", coordinator.uiState.value.failureKind)
        assertEquals(ModeratorUserManagementFailureSection.BANNED, coordinator.uiState.value.failureSection)
        assertNull("the list keeps paging", coordinator.uiState.value.failedPageSection)
    }
}
