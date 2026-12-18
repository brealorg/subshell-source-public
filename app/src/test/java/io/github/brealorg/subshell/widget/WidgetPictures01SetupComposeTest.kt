package io.github.brealorg.subshell.widget

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.brealorg.subshell.ui.theme.SubshellTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * WIDGETPICTURES01_A_WIDGET_HAS_ITS_OWN_SETUP_V1: the Posts widget's setup offers pictures and
 * the background above the place, Done keeps the place, and the Inbox widget's look offers the
 * background alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class WidgetPictures01SetupComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun thePostsSetupChangesTheLookAndDoneFinishes() {
        val changes = mutableListOf<WidgetLook>()
        var done = 0
        composeRule.setContent {
            SubshellTheme {
                var look by remember { mutableStateOf(WidgetLook()) }
                PostsWidgetSourcePicker(
                    current = PostsWidgetSource.Home,
                    communities = listOf("norge"),
                    onPick = {},
                    look = look,
                    onLookChange = { changed -> look = changed; changes += changed },
                    onDone = { done += 1 },
                )
            }
        }

        composeRule.onNodeWithText("Show pictures").assertIsOn().performClick()
        composeRule.onNodeWithText("Show pictures").assertIsOff()
        composeRule.onNodeWithText("Neutral").performClick()
        composeRule.onNodeWithText("Neutral").assertIsSelected()
        composeRule.onNodeWithText("Show posts from").assertExists()
        composeRule.onNodeWithText("Done").performClick()

        assertEquals(
            listOf(WidgetLook(pictures = false), WidgetLook(pictures = false, background = WidgetBackground.NEUTRAL)),
            changes,
        )
        assertEquals(1, done)
    }

    @Test
    fun theInboxLookOffersTheBackgroundAlone() {
        composeRule.setContent {
            SubshellTheme { WidgetLookSection(WidgetLook(), offersPictures = false, onChange = {}) }
        }
        composeRule.onNodeWithText("Show pictures").assertDoesNotExist()
        composeRule.onNodeWithText("Theme colour").assertIsSelected()
    }
}
