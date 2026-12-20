package io.github.brealorg.subshell.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * COMMENTVIDEO01_A_VIDEO_IN_A_COMMENT_IS_A_VIDEO_V1: Reddit puts the bare address of its player in
 * the body for a video uploaded in a comment or a text post; the reader saw that address.
 */
class CommentVideo01ProjectionTest {
    private val address = "https://reddit.com/link/19ucjs8d9x600/video/az6hu6471h8i1/player"
    private val video = RemoteCommentMedia(address, RemoteCommentMediaKind.VIDEO)

    @Test
    fun theBareAddressIsTheVideoAndLeavesTheText() {
        assertEquals(CommentContentProjection("", listOf(video)), projectCommentContent(address))
        assertEquals(
            CommentContentProjection("Look:\n\nNice", listOf(video)),
            projectCommentContent("Look:\n\n$address\n\nNice"),
        )
        assertEquals(CommentContentProjection("Here it is", listOf(video)), projectCommentContent("Here it is $address"))
        assertEquals(CommentContentProjection("", listOf(video)), projectCommentContent("[$address]($address)"))
    }

    @Test
    fun aLinkWithWordsOfItsOwnStaysALink() {
        for (body in listOf("[my clip]($address)", "See [my clip]($address) here", "See [$address]($address) here")) {
            assertEquals(CommentContentProjection(body, emptyList()), projectCommentContent(body))
        }
    }

    @Test
    fun onlyRedditsPlayerAddressNamesAVideo() {
        assertEquals("az6hu6471h8i1", uploadedRedditVideoMediaId(address))
        assertEquals("abc", uploadedRedditVideoMediaId("https://www.reddit.com/link/1yoibok/video/abc/player?x=1"))
        for (other in listOf(
            "https://reddit.com.example.org/link/a/video/abc/player",
            "https://notreddit.com/link/a/video/abc/player",
            "https://example.org/https://reddit.com/link/a/video/abc/player",
            "https://reddit.com/link/a/video/abc",
            "https://reddit.com/link/a/video/../player",
            "https://v.redd.it/abc",
        )) {
            assertNull(other, uploadedRedditVideoMediaId(other))
        }
    }
}
