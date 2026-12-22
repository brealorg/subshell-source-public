package io.github.brealorg.subshell.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.communityposts.communityPostNotificationText
import io.github.brealorg.subshell.communityposts.postPlaceLabel
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.diagnostics.RedditAccessCheckStore
import io.github.brealorg.subshell.harness.RetryOnRobolectricRendererFlake
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.model.PostKind
import io.github.brealorg.subshell.shortcuts.hiddenCommunityShortcutDisabledMessage
import io.github.brealorg.subshell.ui.screens.DiagnosticsScreen
import io.github.brealorg.subshell.ui.screens.MediaViewerScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * REFINE05 group E (refine map 2, 2026-12-21): text in the reader's language and label style.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "nb-w411dp-h891dp")
class Refine05GroupETest {
    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RetryOnRobolectricRendererFlake()).around(composeRule)

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @After
    fun clearStore() {
        RedditAccessCheckStore(context).clear()
    }

    private fun count(text: String) = composeRule.onAllNodesWithText(text).fetchSemanticsNodes().size

    // E1: REFINE05 Diagnostics was English in every language.
    @Test
    fun theDiagnosticsPageIsInTheReadersLanguage() {
        ensureWorkManagerInitialized(context)
        composeRule.setContent { DiagnosticsScreen(onBack = {}) }
        composeRule.waitForIdle()
        assertEquals(1, count("Diagnostikk"))
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Rapporter et problem"))
        assertEquals(1, count("Rapporter et problem"))
        assertEquals(0, count("Report a problem"))
    }

    // E1: REFINE05_A_FAILED_ACCESS_CHECK_DOES_NOT_ASK_TO_SIGN_IN_V1
    @Test
    @Config(qualifiers = "en-w411dp-h891dp")
    fun aFailedAccessCheckDoesNotAskASignedInReaderToSignIn() {
        ensureWorkManagerInitialized(context)
        composeRule.setContent {
            DiagnosticsScreen(onBack = {}, checkRedditAccess = { error("connection dropped") })
        }
        composeRule.waitForIdle()
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Check Reddit access"))
        composeRule.onNode(hasClickAction() and hasText("Check Reddit access"))
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitUntil(5_000) { count("Couldn't check Reddit access. Try again") == 1 }
        assertEquals(0, count("Couldn't check. Sign in to Reddit, then try again"))
    }

    // E2: REFINE05_THE_VIEWER_SHOWS_THE_MEDIA_LABEL_TRANSLATED_V1
    @Test
    fun thePictureViewerShowsTheMediaLabelInTheReadersLanguage() {
        val image = SampleData.posts.first { it.kind == PostKind.IMAGE }.copy(mediaLabel = "Image")
        composeRule.setContent { MediaViewerScreen(post = image, state = SubshellState(), onBack = {}) }
        composeRule.waitForIdle()
        assertEquals(1, count("Bilde"))
        assertEquals(0, count("Image"))
    }

    // E3: REFINE05_THE_SELECTION_MENU_IS_TRANSLATED_V1 (the text-selection menu has no test hook).
    @Test
    fun theSelectionMenuLabelsAreResources() {
        val source = File(
            "src/main/java/io/github/brealorg/subshell/ui/components/PostStyleComposerEditor.kt",
        ).readText()
        assertFalse(Regex("""label = "[A-Z]""").containsMatchIn(source))
    }

    // E4: REFINE05_THE_DISABLED_SHORTCUT_SAYS_WHY_IN_THE_READERS_LANGUAGE_V1
    @Test
    fun theDisabledShortcutMessageIsInTheReadersLanguage() {
        assertEquals("Dette fellesskapet er skjult i subshell", hiddenCommunityShortcutDisabledMessage(context))
    }

    // E5: REFINE05_NOTIFICATIONS_FOLLOW_THE_LABEL_STYLE_V1
    @Test
    @Config(qualifiers = "en")
    fun notificationsFollowTheLabelStyle() {
        val post = SampleData.posts.first().copy(nsfw = false, title = "Hello")
        val classic = communityPostNotificationText(context.resources, "linux", post, false, SubredditLabelStyle.CLASSIC)
        assertEquals("New post in /r/linux", classic.title)
        val plain = communityPostNotificationText(context.resources, "linux", post, false, SubredditLabelStyle.PLAIN)
        assertEquals("New post in linux", plain.title)
        assertEquals("r/linux", postPlaceLabel("linux"))
        assertEquals("/r/linux", postPlaceLabel("linux", SubredditLabelStyle.CLASSIC))
        assertTrue(postPlaceLabel("u_someone", SubredditLabelStyle.CLASSIC).startsWith("/u/"))
    }
}
