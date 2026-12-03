package io.github.brealorg.subshell.data.cache

import io.github.brealorg.subshell.data.network.reddit.RedditListingDataDto
import io.github.brealorg.subshell.data.network.reddit.RedditListingDto
import io.github.brealorg.subshell.data.network.reddit.RedditPollDataDto
import io.github.brealorg.subshell.data.network.reddit.RedditPollOptionDto
import io.github.brealorg.subshell.data.network.reddit.RedditPostDataDto
import io.github.brealorg.subshell.data.network.reddit.RedditThingDto
import io.github.brealorg.subshell.data.network.reddit.toNetworkPage
import io.github.brealorg.subshell.model.Poll
import io.github.brealorg.subshell.model.PollOption
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** POLLAUDIT01_* (flair, user tags and polls review, 2026-12-01). */
class PollAudit01Test {
    private val now = 1_800_000_000L

    private fun livePoll(end: Long?): Poll = requireNotNull(
        RedditListingDto(
            data = RedditListingDataDto(
                children = listOf(
                    RedditThingDto(
                        kind = "t3",
                        data = RedditPostDataDto(
                            id = "poll1",
                            subreddit = "subshell",
                            title = "Poll",
                            pollData = RedditPollDataDto(
                                options = listOf(
                                    RedditPollOptionDto(id = "a", text = "A", voteCount = 2),
                                    RedditPollOptionDto(id = "b", text = "B", voteCount = 1),
                                ),
                                totalVoteCount = 3,
                                votingEndTimestamp = end,
                            ),
                        ),
                    ),
                ),
            ),
        ).toNetworkPage(nowEpochSeconds = now).items.single().poll,
    )

    private fun post(poll: Poll) = Post(
        id = "t3_poll1", community = "subshell", author = "a", age = "1h", title = "Poll",
        score = 1, comments = 0, kind = PostKind.POLL, poll = poll,
    )

    // POLLAUDIT01_THE_TIME_LEFT_IS_COUNTED_WHEN_SHOWN_V1
    @Test
    fun aCachedPollCountsItsTimeLeftFromNow() {
        val poll = livePoll(end = now + 2 * 86_400L)
        val restored = requireNotNull(SubshellCacheCodec.decodePost(SubshellCacheCodec.encodePost(post(poll))).poll)

        assertEquals((now + 2 * 86_400L) * 1_000L, restored.endEpochMillis)
        assertEquals("2d left", restored.timingAt(now * 1_000L))
        // A day and a half later the same cached poll says so, and after the end it is closed.
        assertEquals("12h left", restored.timingAt((now + 36 * 3_600L) * 1_000L))
        assertFalse(restored.closedAt((now + 36 * 3_600L) * 1_000L))
        assertEquals("Closed", restored.timingAt((now + 3 * 86_400L) * 1_000L))
        assertTrue(restored.closedAt((now + 3 * 86_400L) * 1_000L))
    }

    // POLLAUDIT01_THE_TIME_LEFT_IS_COUNTED_WHEN_SHOWN_V1: an older payload (5 fields) keeps its text.
    @Test
    fun anOlderPollPayloadReadsAsBefore() {
        val older = Poll(listOf(PollOption("a", "A", 1), PollOption("b", "B", 2)), 3, "4h left", true, false)
        val encoded = SubshellCacheCodec.encodePost(post(older))
        val fields = SubshellCacheCodec.decodeMutationFields(encoded, expectedSize = 39)
        val pollIndex = fields.indexOfFirst { it != null && it.contains("4h left") }
        val pollFields = SubshellCacheCodec.decodeMutationFields(requireNotNull(fields[pollIndex]), expectedSize = 6)
        val fiveFields = SubshellCacheCodec.encodeMutationFields(*pollFields.take(5).toTypedArray())
        val historical = SubshellCacheCodec.encodeMutationFields(
            *fields.mapIndexed { index, value -> if (index == pollIndex) fiveFields else value }.toTypedArray(),
        )

        val restored = requireNotNull(SubshellCacheCodec.decodePost(historical).poll)
        assertNull(restored.endEpochMillis)
        assertEquals("4h left", restored.timingAt(Long.MAX_VALUE))
        assertFalse(restored.closedAt(Long.MAX_VALUE))
    }

    // POLLAUDIT01_A_POLL_END_IS_A_REAL_DATE_V1
    @Test
    fun anEndNoRealPollHasIsUnavailable() {
        val poll = livePoll(end = Long.MAX_VALUE / 2)
        assertNull(poll.endEpochMillis)
        assertEquals("Voting end unavailable", poll.closesIn)
        assertFalse(poll.isClosed)
    }
}
