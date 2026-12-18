package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.account.RedditModmailConversation
import io.github.brealorg.subshell.data.account.RedditModmailFailedAction
import io.github.brealorg.subshell.data.account.RedditModmailThread
import io.github.brealorg.subshell.data.account.RedditModmailUnreadCounts
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditModmailFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditModmailLoader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditModmailResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditModmailThreadResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditModmailUnreadCountsResult
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditModmailUnreadResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditModmailArchiveRequest
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditModmailArchiveResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditModmailReadStateRequest
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditModmailReadStateResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditModmailSendRequest
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditModmailSendResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditModmailWriter
import io.github.brealorg.subshell.data.auth.reddit.redditModmailReadStateFormRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INBOXSWIPE01_A_MODMAIL_ROW_IS_MARKED_FROM_THE_LIST_V1, _IS_ARCHIVED_FROM_THE_LIST_V1,
 * INBOXSWIPE01_ALL_MODMAIL_IS_MARKED_READ_IN_ONE_REQUEST_V1 and
 * INBOXSWIPE01_THE_MODMAIL_COUNT_IS_KNOWN_BEFORE_MODMAIL_OPENS_V1: a row is marked or archived
 * without opening it, "mark all read" is one request, an unclear answer is read back and never
 * sent again, and the counts can be read alone.
 */
class InboxSwipe01ModmailListTest {
    private val account = "reddit:mod_a"

    private fun conversation(id: String, unread: Boolean) = RedditModmailConversation(
        id = id,
        communityName = "shared",
        subject = "Subject $id",
        participantName = null,
        preview = "preview",
        lastUpdatedEpochSeconds = 1L,
        unread = unread,
        isInternal = false,
        messageCount = 1,
    )

    private var conversations = listOf(conversation("aaa", true), conversation("bbb", true), conversation("ccc", false))
    private var counts = RedditModmailUnreadCounts(new = 2)
    private var listLoads = 0
    private val readRequests = mutableListOf<AuthenticatedRedditModmailReadStateRequest>()
    private val archiveRequests = mutableListOf<AuthenticatedRedditModmailArchiveRequest>()
    private var readAnswer: AuthenticatedRedditModmailReadStateResult = AuthenticatedRedditModmailReadStateResult.Applied

    private val loader = object : AuthenticatedRedditModmailLoader {
        override suspend fun load(accountStableId: String, after: String?): AuthenticatedRedditModmailResult {
            listLoads += 1
            return AuthenticatedRedditModmailResult.Loaded(setOf("shared"), conversations, nextCursor = null)
        }
        override suspend fun loadUnread(accountStableId: String) =
            AuthenticatedRedditModmailUnreadResult.Loaded(emptyList())
        override suspend fun loadUnreadCounts(accountStableId: String) =
            AuthenticatedRedditModmailUnreadCountsResult.Loaded(counts)
        override suspend fun loadThread(accountStableId: String, conversationId: String) =
            AuthenticatedRedditModmailThreadResult.Loaded(
                RedditModmailThread(conversations.single { it.id == conversationId }, messages = emptyList()),
            )
    }

    private val writer = object : AuthenticatedRedditModmailWriter {
        override suspend fun send(request: AuthenticatedRedditModmailSendRequest) =
            AuthenticatedRedditModmailSendResult.Sent
        override suspend fun setArchived(request: AuthenticatedRedditModmailArchiveRequest): AuthenticatedRedditModmailArchiveResult {
            archiveRequests += request
            conversations = conversations.filterNot { it.id == request.conversationId }
            return AuthenticatedRedditModmailArchiveResult.Applied
        }
        override suspend fun setReadState(request: AuthenticatedRedditModmailReadStateRequest): AuthenticatedRedditModmailReadStateResult {
            readRequests += request
            if (readAnswer == AuthenticatedRedditModmailReadStateResult.Applied) {
                val changed = setOf(request.conversationId) + request.otherConversationIds
                conversations = conversations.map { if (it.id in changed) it.copy(unread = request.unread) else it }
            }
            return readAnswer
        }
    }

    private suspend fun coordinator() = ModmailCoordinator(
        capability = null,
        loader = loader,
        writer = writer,
        clientMode = null,
        activeAccountStableId = { account },
    ).also { it.load(account) }

    @Test
    fun aRowIsMarkedReadWithoutOpeningIt() = runBlocking {
        val modmail = coordinator()
        assertNull(modmail.uiState.value.selectedConversationId)

        modmail.setReadFromList(account, listOf("aaa"), unread = false)

        assertEquals(listOf("aaa"), readRequests.map { it.conversationId })
        assertFalse(modmail.uiState.value.conversations.single { it.id == "aaa" }.unread)
    }

    @Test
    fun markAllReadIsOneRequestForEveryUnreadRow() = runBlocking {
        val modmail = coordinator()

        modmail.setReadFromList(account, listOf("aaa", "bbb", "ccc"), unread = false)

        val request = readRequests.single()
        // ccc is read already and is not sent.
        assertEquals(listOf("aaa", "bbb"), listOf(request.conversationId) + request.otherConversationIds)
        val form = redditModmailReadStateFormRequest(listOf(request.conversationId) + request.otherConversationIds, unread = false)
        assertEquals(listOf("conversationIds" to "aaa,bbb"), form.fields)
    }

    @Test
    fun anUnclearAnswerIsReadBackNotSentAgain() = runBlocking {
        val modmail = coordinator()
        val loadsBefore = listLoads
        readAnswer = AuthenticatedRedditModmailReadStateResult.Failed(
            kind = AuthenticatedRedditModmailFailureKind.TRANSPORT,
            outcomeUnknown = true,
        )

        modmail.setReadFromList(account, listOf("aaa"), unread = false)

        assertEquals(1, readRequests.size)
        assertTrue(listLoads > loadsBefore)
        assertEquals(RedditModmailFailedAction.READ_STATE, modmail.uiState.value.failedAction)
    }

    @Test
    fun aRowIsArchivedWithoutOpeningItAndLeavesWhenRedditMovedIt() = runBlocking {
        val modmail = coordinator()

        modmail.setArchivedFromList(account, "bbb", archived = true)

        assertEquals(listOf(true), archiveRequests.map { it.archived })
        assertTrue(modmail.uiState.value.conversations.none { it.id == "bbb" })
    }

    @Test
    fun theCountsAreReadAloneAndTheListStays() = runBlocking {
        val modmail = coordinator()
        val loadsBefore = listLoads
        counts = RedditModmailUnreadCounts(new = 14)

        modmail.refreshUnreadCounts(account)

        assertEquals(loadsBefore, listLoads)
        assertEquals(14, modmail.uiState.value.unreadCount)
    }
}
