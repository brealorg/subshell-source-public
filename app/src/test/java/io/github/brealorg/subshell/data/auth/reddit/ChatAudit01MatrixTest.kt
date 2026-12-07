package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.data.account.DirectChatLiveFailureKind
import io.github.brealorg.subshell.data.account.DirectChatReactionFailureKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** CHATAUDIT01_* on the Matrix side (Direct Chat review, 2026-12-01). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ChatAudit01MatrixTest {
    private val fixture = MatrixTestFixture()
    private val reactionGif = "g6akcitga7081.gif"
    private val target = "\$target"

    private fun reactionWriter() = RedditChatMatrixReactionWriter(
        capability = fixture.capability,
        tokenProvider = fixture.tokenSource,
        client = fixture.client,
        ioDispatcher = Dispatchers.IO,
        sessionCache = fixture.sessionCache,
    )

    private fun react() = runBlocking { reactionWriter().react(fixture.account, fixture.participant, target, reactionGif) }

    // CHATAUDIT01_AN_UNCONFIRMED_REACTION_IS_NEVER_SENT_AGAIN_V1
    @Test
    fun aReactionAnsweredWithAServerErrorIsReadBackByItsTransaction() {
        fixture.warmCache()
        var transaction = ""
        fixture.respond = { request ->
            if (request.method == "PUT") {
                transaction = request.path.substringAfterLast('/')
                MatrixAnswer.Json(502, "{}")
            } else {
                MatrixAnswer.Json(
                    200,
                    """{"rooms":{"join":{"${fixture.roomId}":{"timeline":{"events":[
                       {"type":"m.reaction","event_id":"${'$'}landed","unsigned":{"transaction_id":"$transaction"}}]}}}}}""",
                )
            }
        }

        assertEquals(AuthenticatedRedditDirectChatReactionResult.Accepted("\$landed", target, reactionGif), react())
        assertEquals(1, fixture.requests.count { it.method == "PUT" })
    }

    @Test
    fun aReactionThatCannotBeToldIsUnknownNotFailed() {
        fixture.warmCache()
        fixture.respond = { request ->
            if (request.method == "PUT") MatrixAnswer.Json(200, "{}") else MatrixAnswer.Json(200, """{"rooms":{}}""")
        }

        val result = react() as AuthenticatedRedditDirectChatReactionResult.Failed
        assertEquals(DirectChatReactionFailureKind.OUTCOME_UNKNOWN, result.kind)
        assertEquals(1, fixture.requests.count { it.method == "PUT" })
    }

    private fun syncBody(nextBatch: String) =
        """{"next_batch":"$nextBatch","rooms":{"join":{"${fixture.roomId}":{"timeline":{"events":[]}}}}}"""

    // CHATAUDIT01_AN_OPEN_CHAT_KEEPS_ITS_ROOM_V1
    @Test
    fun anOpenChatKeepsItsRoomForTheWritersPastThirtyMinutes() = runBlocking {
        var now = 0L
        val cache = RedditChatMatrixSessionCache(nowEpochMs = { now })
        cache.rememberIdentity(fixture.webToken, fixture.providerAccountId, fixture.ownMatrixUserId)
        cache.rememberRoom(fixture.webToken, fixture.providerAccountId, fixture.participant, fixture.roomId, null)
        fixture.respond = { request ->
            when (request.query["since"]) {
                null -> MatrixAnswer.Json(200, syncBody("s1"))
                // 31 minutes pass during the long poll, then a sync goes through.
                "s1" -> {
                    now = 31 * 60 * 1_000L
                    MatrixAnswer.Json(200, syncBody("s2"))
                }
                else -> MatrixAnswer.Json(500, "{}")
            }
        }
        val reader = RedditChatMatrixLiveReader(
            capability = fixture.capability,
            tokenProvider = fixture.tokenSource,
            client = fixture.client,
            ioDispatcher = Dispatchers.IO,
            sessionCache = cache,
            participantIds = fixture.participantIds,
        )
        reader.stream(fixture.account, fixture.participant, null, {}, {}, {}, {}, {})

        assertEquals(fixture.roomId, cache.roomFor(fixture.webToken, fixture.providerAccountId, fixture.participant))
    }

    // CHATAUDIT01_ANOTHER_ACCOUNTS_TOKEN_IS_LEFT_ALONE_V1
    @Test
    fun aWebSessionOfAnotherAccountKeepsItsToken() = runBlocking {
        fixture.respond = { request ->
            if (request.path.endsWith("/account/whoami")) {
                MatrixAnswer.Json(200, """{"user_id":"@t2_someoneelse:reddit.com"}""")
            } else {
                error("must not reach ${request.path}")
            }
        }
        val reader = RedditChatMatrixLiveReader(
            capability = fixture.capability,
            tokenProvider = fixture.tokenSource,
            client = fixture.client,
            ioDispatcher = Dispatchers.IO,
            sessionCache = fixture.sessionCache,
            participantIds = fixture.participantIds,
        )

        val result = reader.stream(fixture.account, fixture.participant, null, {}, {}, {}, {}, {})

        assertEquals(AuthenticatedRedditDirectChatLiveResult.Failed(DirectChatLiveFailureKind.SESSION), result)
        assertTrue(fixture.invalidatedTokens.isEmpty())
    }
}
