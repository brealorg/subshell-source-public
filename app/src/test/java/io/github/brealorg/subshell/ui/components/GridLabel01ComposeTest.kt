package io.github.brealorg.subshell.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.ui.PostLayout
import io.github.brealorg.subshell.ui.SubshellState
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** GRIDLABEL01_A_TEXT_TILE_PUTS_ITS_LABELS_ABOVE_THE_TEXT_V1 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-420dpi")
class GridLabel01ComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Application = ApplicationProvider.getApplicationContext()

    private fun textPost(pinned: Boolean) = Post(
        id = "t3_gridlabel", community = "space", author = "someone", age = "2d", title = "Weekly questions",
        body = "Please sort comments by new to find questions that would otherwise be buried.",
        score = 16, comments = 6, kind = PostKind.TEXT, mediaLabel = "Text", remoteImageUri = null, pinned = pinned,
    )

    private fun bounds(text: String, substring: Boolean = false) =
        composeRule.onAllNodesWithText(text, substring = substring, useUnmergedTree = true)
            .fetchSemanticsNodes().single().boundsInRoot

    @Test
    fun aPinnedTextTileStartsItsTextUnderTheLabel() {
        val state = SubshellState(initialInteractionSideConfigured = true)
        composeRule.setContent {
            SubshellTheme {
                Box(Modifier.width(190.dp)) {
                    PostCard(post = textPost(pinned = true), state = state, onOpen = {}, layout = PostLayout.GRID)
                }
            }
        }
        composeRule.waitForIdle()
        val label = bounds(context.getString(R.string.feed_label_pinned))
        val text = bounds("Please sort comments", substring = true)
        assertTrue("the label ends at ${label.bottom}, the text starts at ${text.top}", label.bottom <= text.top)
    }
}
