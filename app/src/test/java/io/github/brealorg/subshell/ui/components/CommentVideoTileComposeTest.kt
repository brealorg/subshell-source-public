package io.github.brealorg.subshell.ui.components

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.model.projectCommentContent
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** COMMENTVIDEO01: a video in a comment is a tile that plays it, not an address. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-w411dp-h891dp")
class CommentVideoTileComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val address = "https://reddit.com/link/19ucjs8d9x600/video/az6hu6471h8i1/player"
    private val opened = mutableListOf<String>()

    private fun show(policy: CommentMediaPolicy, content: @androidx.compose.runtime.Composable () -> Unit) {
        composeRule.setContent {
            SubshellTheme {
                CompositionLocalProvider(
                    LocalCommentMediaPolicy provides policy,
                    LocalUriHandler provides object : UriHandler {
                        override fun openUri(uri: String) {
                            opened += uri
                        }
                    },
                ) { content() }
            }
        }
    }

    private fun posters() = composeRule.onAllNodesWithTag(COMMENT_VIDEO_POSTER_TEST_TAG, useUnmergedTree = true)
        .fetchSemanticsNodes().size

    @Test
    fun aTapPlaysTheVideoAndTheAddressIsNotShown() {
        show(CommentMediaPolicy()) { CommentContent(source = "Look\n\n$address") }
        composeRule.onNodeWithText("Look").assertTextEquals("Look")
        assertEquals(0, composeRule.onAllNodesWithText("player", substring = true).fetchSemanticsNodes().size)
        assertEquals(1, posters())
        val tile = composeRule.onNodeWithTag(COMMENT_VIDEO_TEST_TAG)
        tile.assertContentDescriptionEquals("Comment video")
        assertEquals("Play video", tile.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        assertTrue(tile.fetchSemanticsNode().config.contains(SemanticsActions.OnLongClick))
        tile.performClick()
        assertEquals(listOf(address), opened)
    }

    @Test
    fun wherePicturesMayNotLoadNothingIsFetchedAndATapStillPlays() {
        show(CommentMediaPolicy(loadAutomatically = false)) { CommentContent(source = address) }
        assertEquals(0, posters())
        assertEquals(0, composeRule.onAllNodesWithTag(COMMENT_MEDIA_PLACEHOLDER_TEST_TAG).fetchSemanticsNodes().size)
        composeRule.onNodeWithTag(COMMENT_VIDEO_TEST_TAG).performClick()
        assertEquals(listOf(address), opened)
    }

    @Test
    fun aPreviewWithoutActionsOffersNoLongPress() {
        show(CommentMediaPolicy()) { RemoteCommentMediaPreviews(source = address) }
        assertFalse(
            composeRule.onNodeWithTag(COMMENT_VIDEO_TEST_TAG).fetchSemanticsNode().config.contains(SemanticsActions.OnLongClick),
        )
    }

    @Test
    fun theActionsShareAndSaveItAsAVideo() {
        val post = projectCommentContent(address).media.single().actionTarget().video
        assertEquals(PostKind.VIDEO, post?.kind)
        assertEquals("https://v.redd.it/az6hu6471h8i1/DASHPlaylist.mpd", post?.remoteVideoUri)
        assertEquals(null, projectCommentContent("https://i.redd.it/a.png").media.single().actionTarget().video)
    }
}
