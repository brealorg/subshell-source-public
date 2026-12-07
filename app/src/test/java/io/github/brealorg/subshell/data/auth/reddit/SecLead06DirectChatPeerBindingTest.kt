package io.github.brealorg.subshell.data.auth.reddit

import io.github.brealorg.subshell.data.account.MessageReplyChannel
import io.github.brealorg.subshell.data.account.MessageReplyFailureKind
import io.github.brealorg.subshell.data.account.MessageReplyMediaAttachment
import io.github.brealorg.subshell.data.account.MessageReplyRequest
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SECLEAD06_THE_PEER_IS_BOUND_BY_ITS_ACCOUNT_ID_V1 (security audit run 1, lead 6): the Direct Chat
 * room and peer are the participant's own Matrix user (`@t2_<Reddit account id>:reddit.com`), never
 * a room member that set the participant's name as its displayname.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecLead06DirectChatPeerBindingTest {
    private val fixture = MatrixTestFixture()
    private val directory = createTempDirectory("seclead06").toFile()
    private val impostorRoom = "!impostor:reddit.com"
    private val impostor = "@t2_impostor:reddit.com"

    @After
    fun cleanUp() {
        directory.deleteRecursively()
    }

    private val stager = RedditMediaUploadSource { _, _ ->
        RedditMediaStageResult.Staged(
            file = File(directory, "picture-${System.nanoTime()}.gif").apply { writeBytes(byteArrayOf(1, 2, 3)) },
            fileName = "picture.gif",
            mimeType = "image/gif",
            sizeBytes = 3L,
        )
    }

    private fun writer(participantIds: RedditChatParticipantIdSource = fixture.participantIds) = RedditChatMatrixMediaWriter(
        tokenProvider = fixture.tokenSource,
        mediaSource = stager,
        client = fixture.client,
        ioDispatcher = Dispatchers.IO,
        sessionCache = fixture.sessionCache,
        participantIds = participantIds,
    )

    private fun send(writer: RedditChatMatrixMediaWriter = writer()) = runBlocking {
        writer.send(
            MessageReplyRequest(
                accountStableId = fixture.account,
                inboxItemId = "t4_chat",
                parentFullname = "t4_chat",
                channel = MessageReplyChannel.DIRECT_CHAT,
                text = "",
                media = MessageReplyMediaAttachment(uri = "content://media/1", mimeType = "image/gif"),
                directChatParticipantUsername = fixture.participant,
            ),
            expectedProviderAccountId = fixture.providerAccountId,
        )
    }

    private fun member(userId: String, name: String) =
        """{"type":"m.room.member","state_key":"$userId","content":{"membership":"join","displayname":"$name"}}"""

    private fun room(id: String, vararg members: String) =
        """"$id":{"state":{"events":[${members.joinToString(",")}]}}"""

    private fun answer(vararg rooms: String): (RecordedMatrixRequest) -> MatrixAnswer = { request ->
        val path = decode(request.path)
        when {
            path.endsWith("/account/whoami") -> MatrixAnswer.Json(200, """{"user_id":"${fixture.ownMatrixUserId}"}""")
            path.endsWith("/sync") -> MatrixAnswer.Json(200, """{"rooms":{"join":{${rooms.joinToString(",")}}}}""")
            path.endsWith("/members") -> MatrixAnswer.Json(404, "{}")
            path == "/_matrix/media/v3/upload" -> MatrixAnswer.Json(200, """{"content_uri":"mxc://reddit.com/m1"}""")
            path.contains("/send/m.room.message/") -> MatrixAnswer.Json(200, """{"event_id":"${'$'}sent"}""")
            else -> MatrixAnswer.Json(404, "{}")
        }
    }

    private val impostorRoomJson
        get() = room(impostorRoom, member(fixture.ownMatrixUserId, "me"), member(impostor, fixture.participant))

    private val genuineRoomJson
        get() = room(fixture.roomId, member(fixture.ownMatrixUserId, "me"), member(fixture.peerMatrixUserId, "renamed"))

    private fun uploadsOrSends() = fixture.requests.filter {
        val path = decode(it.path)
        path.contains("/upload") || path.contains("/send/")
    }

    @Test
    fun aMemberWearingTheParticipantsNameGetsNoImage() {
        fixture.respond = answer(impostorRoomJson)

        val failed = send() as AuthenticatedRedditMessageReplyResult.Failed

        assertEquals(MessageReplyFailureKind.CHAT_ROOM_UNAVAILABLE, failed.kind)
        assertTrue(uploadsOrSends().isEmpty())
        assertNull(fixture.cachedRoom())
    }

    @Test
    fun theRoomSharedWithTheParticipantsOwnUserIsChosen() {
        fixture.respond = answer(impostorRoomJson, genuineRoomJson)

        val result = send()

        assertTrue(result.toString(), result is AuthenticatedRedditMessageReplyResult.Accepted)
        assertEquals(fixture.roomId, fixture.cachedRoom())
        val sends = fixture.requests.filter { decode(it.path).contains("/send/") }
        assertTrue(sends.isNotEmpty())
        assertTrue(sends.all { decode(it.path).contains("/rooms/${fixture.roomId}/") })
        assertFalse(fixture.requests.any { decode(it.path).contains(impostorRoom) })
    }

    @Test
    fun withoutABoundPeerNoRoomIsGuessed() {
        fixture.respond = answer(genuineRoomJson)

        val failed = send(writer(participantIds = RedditChatParticipantIdSource.Unbound))
            as AuthenticatedRedditMessageReplyResult.Failed

        assertEquals(MessageReplyFailureKind.CHAT_ROOM_UNAVAILABLE, failed.kind)
        assertTrue(uploadsOrSends().isEmpty())
    }

    @Test
    fun aLiveMessageFromAThirdMemberIsNotShownAsTheParticipants() {
        fun message(id: String, sender: String) =
            """{"type":"m.room.message","event_id":"$id","sender":"$sender","origin_server_ts":1000000,""" +
                """"content":{"msgtype":"m.text","body":"hello"}}"""
        val events = Json.parseToJsonElement(
            "[${message("\$a", fixture.peerMatrixUserId)},${message("\$b", fixture.ownMatrixUserId)},${message("\$c", impostor)}]",
        ) as JsonArray

        val bubbles = redditChatMatrixTimelineMessages(
            events = events,
            ownUserId = fixture.ownMatrixUserId,
            ownUsername = "self",
            participantUsername = fixture.participant,
            peerUserId = fixture.peerMatrixUserId,
        )

        assertEquals(listOf("\$a", "\$b"), bubbles.map { it.id })
        assertEquals(listOf(fixture.participant, "self"), bubbles.map { it.sender })
    }

    @Test
    fun theBoundUserIsTheAccountIdsMatrixUser() {
        assertEquals("@t2_alice1:reddit.com", redditMatrixUserIdOf("alice1"))
        assertEquals("@t2_alice1:reddit.com", redditMatrixUserIdOf("t2_alice1"))
    }

    private fun decode(path: String): String = java.net.URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
}
