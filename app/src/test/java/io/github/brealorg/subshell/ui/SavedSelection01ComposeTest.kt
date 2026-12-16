package io.github.brealorg.subshell.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.ui.app.rememberChromeHiddenFractions
import io.github.brealorg.subshell.ui.screens.LongPressSelectsOnly
import io.github.brealorg.subshell.ui.screens.SavedSelectionBar
import io.github.brealorg.subshell.ui.screens.selectOnLongPress
import io.github.brealorg.subshell.ui.screens.stickyBelowTopPadding
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SAVEDSELECTION01_THE_BAR_STAYS_BELOW_THE_TOP_PADDING_V1: on You › Library the list's top
 * content padding lies under the top bar; Saved's selection bar must stop below it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class SavedSelection01ComposeTest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private var closed = 0
    private var rowTaps = 0
    private lateinit var listState: LazyListState

    private fun showList() {
        composeRule.setContent {
            SubshellTheme {
                listState = rememberLazyListState()
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(top = TOP_PADDING.dp),
                ) {
                    item("header") { Text("Profile", Modifier.height(50.dp)) }
                    stickyHeader("saved-selection") {
                        SavedSelectionBar(
                            count = 2,
                            allSelected = false,
                            folderName = null,
                            onClose = { closed++ },
                            onSelectAll = {},
                            onAddToFolder = {},
                            onRemoveFromFolder = {},
                            onUnsave = {},
                            modifier = Modifier.stickyBelowTopPadding(listState, "saved-selection").testTag("bar"),
                        )
                    }
                    items(80) { n ->
                        Text("Saved $n", Modifier.fillMaxWidth().height(60.dp).clickable { rowTaps++ })
                    }
                }
            }
        }
    }

    private fun scrollBy(dp: Int) {
        composeRule.runOnIdle {
            val px = dp * composeRule.density.density
            runBlocking { listState.scrollBy(px) }
        }
        composeRule.waitForIdle()
    }

    private fun barTop(): Float =
        composeRule.onNodeWithTag("bar").getUnclippedBoundsInRoot().top.value

    @Test
    fun aPinnedBarStopsWhereTheContentStarts() {
        showList()
        scrollBy(3_000)
        assertEquals("the bar's top after a long scroll", TOP_PADDING.toFloat(), barTop(), 1f)
        composeRule.onNodeWithContentDescription("Close").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun aBarOnItsWayUpStaysAboveTheRowsUnderIt() {
        showList()
        // The header has passed the content's start but is not pinned yet: rows overlap it.
        scrollBy(50 + TOP_PADDING / 2)
        assertEquals("the bar stops at the content's start", TOP_PADDING.toFloat(), barTop(), 1f)
        composeRule.onNodeWithContentDescription("Close").performClick()
        assertEquals("the tap reached the bar, not the row under it", 1 to 0, closed to rowTaps)
    }

    /** SAVEDSELECTION01_THE_TOP_BAR_STAYS_WHILE_ITEMS_ARE_SELECTED_V1 */
    @Test
    fun theTopBarStaysShownWhileSavedItemsAreSelected() {
        val state = SubshellState()
        var hidden = -1f
        composeRule.setContent {
            val (top, _) = rememberChromeHiddenFractions(state, activeInboxContextualSelection = null)
            hidden = top.value
        }
        composeRule.runOnIdle { state.chromeVisible = false }
        composeRule.waitForIdle()
        assertEquals("scrolled down, nothing selected: the bar is away", 1f, hidden, 0.001f)
        composeRule.runOnIdle { state.savedSelectionActive = true }
        composeRule.waitForIdle()
        assertEquals("saved items selected: the bar is shown", 0f, hidden, 0.001f)
    }

    /** SAVEDSELECTION01_A_LONG_PRESS_ON_A_SAVED_ROW_ONLY_SELECTS_V1 */
    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun aLongPressOnAPictureInASavedRowOnlySelects() {
        var rowSelected = 0
        var pictureTaps = 0
        var pictureActions = 0
        composeRule.setContent {
            SubshellTheme {
                Box(Modifier.selectOnLongPress { rowSelected++ }) {
                    LongPressSelectsOnly {
                        Box(
                            Modifier.size(200.dp).testTag("picture").combinedClickable(
                                onClick = { pictureTaps++ },
                                onLongClick = { pictureActions++ },
                            ),
                        )
                    }
                }
            }
        }
        composeRule.onNodeWithTag("picture").performTouchInput { down(center); advanceEventTime(1_000); up() }
        composeRule.waitForIdle()
        assertEquals("a long press selects the row and opens nothing", 1 to 0, rowSelected to pictureActions)
        composeRule.onNodeWithTag("picture").performClick()
        assertEquals("a tap still opens the picture", 1, pictureTaps)
    }

    private companion object {
        const val TOP_PADDING = 100
    }
}
