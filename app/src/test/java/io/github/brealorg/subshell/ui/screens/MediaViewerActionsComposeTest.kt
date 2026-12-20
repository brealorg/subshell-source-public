package io.github.brealorg.subshell.ui.screens

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.model.GalleryItem
import io.github.brealorg.subshell.model.MediaFormat
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.ViewerControlsHide
import io.github.brealorg.subshell.ui.error.LocalViewportErrorHostState
import io.github.brealorg.subshell.ui.error.ViewportErrorHostState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Issue #35: the fullscreen viewers offer share and download for post media and comment images.
 * VIEWER01: the title is above the picture, the actions below, and they stay as long as chosen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class MediaViewerActionsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val image = SampleData.posts.first { it.kind == PostKind.IMAGE }
    private val gallery: Post = image.copy(
        id = "t3_viewer01",
        kind = PostKind.GALLERY,
        gallery = (1..3).map {
            GalleryItem(
                id = "g$it",
                label = "Picture $it",
                format = MediaFormat.IMAGE,
                remoteImageUri = "https://i.redd.it/g$it.jpg",
                caption = "Caption $it",
            )
        },
    )

    @Test
    fun anImagePostHasItsTitleAboveAndShareAndDownloadBelow() {
        composeRule.setContent { MediaViewerScreen(post = image, state = SubshellState(), onBack = {}) }
        composeRule.onNodeWithContentDescription("Back").assertIsEnabled()
        composeRule.onNodeWithText("Share").assertIsEnabled()
        composeRule.onNodeWithText("Download").assertIsEnabled()
        val middle = 891f / 2
        assertTrue(composeRule.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot().bottom.value < middle)
        assertTrue(composeRule.onNodeWithText("Share").getUnclippedBoundsInRoot().top.value > middle)
        assertTrue(composeRule.onNodeWithText("Download").getUnclippedBoundsInRoot().top.value > middle)
    }

    @Test
    fun aCommentImageHasShareAndDownloadToo() {
        composeRule.setContent {
            CommentMediaViewerScreen(uri = "https://i.redd.it/example.jpg", onBack = {})
        }
        composeRule.onNodeWithContentDescription("Back").assertIsEnabled()
        composeRule.onNodeWithText("Share").assertIsEnabled()
        composeRule.onNodeWithText("Download").assertIsEnabled()
    }

    @Test
    fun aGalleryCaptionStaysClearOfTheActions() {
        composeRule.setContent { MediaViewerScreen(post = gallery, state = SubshellState(), onBack = {}) }
        composeRule.waitForIdle()
        val caption = composeRule.onNodeWithText("Caption 1").getUnclippedBoundsInRoot()
        val share = composeRule.onNodeWithText("Share").getUnclippedBoundsInRoot()
        assertTrue("caption $caption, share $share", caption.bottom <= share.top)
    }

    @Test
    fun theControlsHideAfterTheChosenTime() {
        composeRule.mainClock.autoAdvance = false
        val state = SubshellState(initialViewerControlsHide = ViewerControlsHide.AFTER_5_SECONDS)
        composeRule.setContent { MediaViewerScreen(post = image, state = state, onBack = {}) }
        composeRule.mainClock.advanceTimeBy(4_000)
        assertEquals(1, backButtons())
        composeRule.mainClock.advanceTimeBy(3_000)
        assertEquals(0, backButtons())
    }

    @Test
    fun neverKeepsTheControlsUntilThePictureIsTapped() {
        composeRule.mainClock.autoAdvance = false
        val state = SubshellState(initialViewerControlsHide = ViewerControlsHide.NEVER)
        composeRule.setContent { MediaViewerScreen(post = image, state = state, onBack = {}) }
        composeRule.mainClock.advanceTimeBy(120_000)
        assertEquals(1, backButtons())
        togglePicture()
        assertEquals(0, backButtons())
        togglePicture()
        composeRule.mainClock.advanceTimeBy(120_000)
        assertEquals(1, backButtons())
    }

    @Test
    fun anOpenDownloadMenuKeepsTheControls() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent { MediaViewerScreen(post = gallery, state = SubshellState(), onBack = {}) }
        composeRule.mainClock.advanceTimeBy(500)
        composeRule.onNodeWithText("Download").performClick()
        composeRule.mainClock.advanceTimeBy(20_000)
        assertEquals(1, composeRule.onAllNodesWithText("Download this picture").fetchSemanticsNodes().size)
        assertEquals(1, composeRule.onAllNodesWithText("Download all 3").fetchSemanticsNodes().size)
        assertEquals(1, backButtons())
    }

    @Test
    fun noticesStayAboveTheActionsWhileTheyShow() {
        val notices = ViewportErrorHostState()
        val state = SubshellState(initialViewerControlsHide = ViewerControlsHide.NEVER)
        composeRule.setContent {
            CompositionLocalProvider(LocalViewportErrorHostState provides notices) {
                MediaViewerScreen(post = image, state = state, onBack = {})
            }
        }
        composeRule.waitForIdle()
        assertTrue("${notices.bottomClearance}", notices.bottomClearance.value >= 48f)
        togglePicture()
        assertEquals(0f, notices.bottomClearance.value)
    }

    private fun backButtons() = composeRule.onAllNodesWithContentDescription("Back").fetchSemanticsNodes().size

    private fun togglePicture() {
        val toggles = SemanticsMatcher("shows or hides the controls") { node ->
            node.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label == "Show or hide controls"
        }
        composeRule.onNode(toggles).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(1_000)
    }
}
