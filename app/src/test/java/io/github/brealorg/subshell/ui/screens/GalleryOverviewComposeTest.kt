package io.github.brealorg.subshell.ui.screens

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.activity.ComponentActivity
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.model.GalleryItem
import io.github.brealorg.subshell.model.MediaFormat
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.ViewerControlsHide
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** VIEWER02: the viewer shows every picture of a gallery in a grid and returns to the right one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class GalleryOverviewComposeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val image = SampleData.posts.first { it.kind == PostKind.IMAGE }
    private var left = 0

    private fun gallery(count: Int): Post = image.copy(
        id = "t3_viewer02_$count",
        kind = PostKind.GALLERY,
        // One media id twice: Reddit allows it, and the grid's keys must not clash.
        gallery = (1..count).map {
            GalleryItem(
                id = if (it == 2) "g1" else "g$it",
                label = "Picture $it",
                format = MediaFormat.IMAGE,
                remoteImageUri = "https://i.redd.it/g$it.jpg",
            )
        },
    )

    private fun show(post: Post, index: Int = 0): SubshellState {
        val state = SubshellState(initialViewerControlsHide = ViewerControlsHide.NEVER)
        state.openMedia(post, index)
        composeRule.setContent { MediaViewerScreen(post = post, state = state, onBack = { left++ }) }
        composeRule.waitForIdle()
        return state
    }

    @Test
    fun theGridMarksThePictureOnScreenAndOpensTheOneTapped() {
        val state = show(gallery(5), index = 2)
        composeRule.onNodeWithText("All pictures").performClick()
        composeRule.onNodeWithText("5 pictures").assertExists()
        composeRule.onNodeWithText("Download all 5").assertIsEnabled()
        composeRule.onNodeWithContentDescription("Open image 3 of 5 full screen").assertIsSelected()
        composeRule.onNodeWithContentDescription("Open image 5 of 5 full screen").assertIsNotSelected()

        composeRule.onNodeWithContentDescription("Open image 5 of 5 full screen").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("5 / 5").assertExists()
        assertEquals(4, state.selectedMediaIndex)
        assertEquals(0, left)
    }

    @Test
    fun backLeavesTheGridForTheSamePictureAndThenTheViewer() {
        val state = show(gallery(5), index = 2)
        composeRule.onNodeWithText("All pictures").performClick()
        composeRule.waitForIdle()
        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("3 / 5").assertExists()
        assertEquals(2, state.selectedMediaIndex)
        assertEquals(0, left)

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        composeRule.waitForIdle()
        assertEquals(1, left)
    }

    @Test
    fun aLongGalleryOpensWithTheMarkedPictureInView() {
        show(gallery(20), index = 18)
        composeRule.onNodeWithText("All pictures").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Open image 19 of 20 full screen").assertIsDisplayed().assertIsSelected()
    }

    @Test
    fun onePictureHasNoGrid() {
        show(gallery(1))
        assertEquals(0, composeRule.onAllNodesWithText("All pictures").fetchSemanticsNodes().size)
    }
}
