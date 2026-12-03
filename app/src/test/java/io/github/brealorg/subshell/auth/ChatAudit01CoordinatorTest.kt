package io.github.brealorg.subshell.auth

import io.github.brealorg.subshell.data.account.DirectChatLiveFailureKind
import io.github.brealorg.subshell.data.account.DirectChatReactionFailureKind
import io.github.brealorg.subshell.data.account.DirectChatStartPhase
import io.github.brealorg.subshell.data.account.DirectChatStartRequest
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditDirectChatLiveReader
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditDirectChatLiveResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditDirectChatReactionResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditDirectChatReactionWriter
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditDirectChatStartResult
import io.github.brealorg.subshell.data.auth.reddit.AuthenticatedRedditDirectChatStartWriter
import io.github.brealorg.subshell.model.MessageBubble
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** CHATAUDIT01_* in the coordinator (Direct Chat review, 2026-12-01). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChatAudit01CoordinatorTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val cacheExecutor = Executors.newSingleThreadExecutor()

    @After
    fun tearDown() {
        scope.cancel()
        cacheExecutor.shutdownNow()
    }

    private fun coordinator(
        start: AuthenticatedRedditDirectChatStartWriter? = null,
        reader: AuthenticatedRedditDirectChatLiveReader? = null,
        reaction: AuthenticatedRedditDirectChatReactionWriter? = null,
    ) = DirectChatCoordinator(
        directChatStartWriter = start,
        directChatLiveReader = reader,
        directChatTypingWriter = null,
        directChatRedactionWriter = null,
        directChatReactionWriter = reaction,
        directChatReactionPresentationCache = null,
        directChatReactionRelationsProbeReader = null,
        onChatStarted = {},
        scope = scope,
        cacheDispatcher = cacheExecutor.asCoroutineDispatcher(),
    )

    // CHATAUDIT01_A_START_IN_FLIGHT_IS_NEVER_DROPPED_V1
    @Test
    fun aStartStillSendingForOneAccountBlocksASecondSendAfterAnotherAccountsStart() {
        val calls = mutableMapOf<String, Int>()
        val writer = object : AuthenticatedRedditDirectChatStartWriter {
            override suspend fun start(request: DirectChatStartRequest): AuthenticatedRedditDirectChatStartResult {
                calls[request.accountStableId] = (calls[request.accountStableId] ?: 0) + 1
                if (request.accountStableId == "reddit:a") CompletableDeferred<Unit>().await()
                return AuthenticatedRedditDirectChatStartResult.Failed(
                    kind = io.github.brealorg.subshell.data.account.DirectChatStartFailureKind.HTTP,
                )
            }
        }
        val chat = coordinator(start = writer)
        chat.startRedditDirectChat(DirectChatStartRequest("reddit:a", "bob", "hello"))
        assertEquals(DirectChatStartPhase.SENDING, chat.directChatStartUiState.value.phase)

        chat.startRedditDirectChat(DirectChatStartRequest("reddit:b", "carol", "hi"))
        chat.startRedditDirectChat(DirectChatStartRequest("reddit:a", "bob", "hello"))

        assertEquals(1, calls["reddit:a"])
    }

    /** Fails each stream with [kinds] in turn, then waits until it is cancelled. */
    private class Reader(private val kinds: List<DirectChatLiveFailureKind>) : AuthenticatedRedditDirectChatLiveReader {
        val streams = AtomicInteger()
        var onMessages: ((List<MessageBubble>) -> Unit)? = null

        override suspend fun stream(
            accountStableId: String,
            participantUsername: String,
            since: String?,
            onConnected: () -> Unit,
            onCursor: (String) -> Unit,
            onMessages: (List<MessageBubble>) -> Unit,
            onPeerTyping: (Boolean) -> Unit,
            onRedactions: (List<String>) -> Unit,
        ): AuthenticatedRedditDirectChatLiveResult {
            this.onMessages = onMessages
            val index = streams.getAndIncrement()
            kinds.getOrNull(index)?.let { return AuthenticatedRedditDirectChatLiveResult.Failed(it) }
            CompletableDeferred<Unit>().await()
            error("not reached")
        }
    }

    // CHATAUDIT01_A_DROPPED_LIVE_CHAT_RECONNECTS_V1
    @Test
    fun aChatThatDropsOnANetworkBlipConnectsAgain() {
        val reader = Reader(listOf(DirectChatLiveFailureKind.TRANSPORT))
        val chat = coordinator(reader = reader)
        chat.startRedditDirectChatLive("reddit:a", "t4_chat", "bob")
        Thread.sleep(DIRECT_CHAT_LIVE_RECONNECT_PAUSES_MS.first() + 600)
        assertEquals(2, reader.streams.get())
    }

    @Test
    fun leavingTheChatStopsTheTries() {
        val reader = Reader(listOf(DirectChatLiveFailureKind.TRANSPORT))
        val chat = coordinator(reader = reader)
        chat.startRedditDirectChatLive("reddit:a", "t4_chat", "bob")
        chat.stopRedditDirectChatLive("reddit:a", "t4_chat")
        Thread.sleep(DIRECT_CHAT_LIVE_RECONNECT_PAUSES_MS.first() + 600)
        assertEquals(1, reader.streams.get())
    }

    // CHATAUDIT01_AN_UNCONFIRMED_REACTION_IS_NEVER_SENT_AGAIN_V1
    @Test
    fun aReactionWhoseOutcomeIsUnknownIsNotSentAgain() {
        val reader = Reader(emptyList())
        val sent = AtomicInteger()
        val writer = object : AuthenticatedRedditDirectChatReactionWriter {
            override suspend fun react(
                accountStableId: String,
                participantUsername: String,
                targetEventId: String,
                reactionKey: String,
            ): AuthenticatedRedditDirectChatReactionResult {
                sent.incrementAndGet()
                return AuthenticatedRedditDirectChatReactionResult.Failed(DirectChatReactionFailureKind.OUTCOME_UNKNOWN)
            }
        }
        val chat = coordinator(reader = reader, reaction = writer)
        chat.startRedditDirectChatLive("reddit:a", "t4_chat", "bob")
        requireNotNull(reader.onMessages)(
            listOf(MessageBubble(id = "\$m1", sender = "bob", age = "now", body = "hi", createdEpochSeconds = 1L)),
        )

        repeat(2) { chat.reactRedditDirectChatMessage("reddit:a", "t4_chat", "bob", "\$m1", "g6akcitga7081.gif") }

        assertEquals(1, sent.get())
    }
}
