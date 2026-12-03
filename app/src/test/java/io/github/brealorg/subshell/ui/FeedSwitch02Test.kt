package io.github.brealorg.subshell.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** FEEDSWITCH02 (review of FEEDSWITCH01, 2026-11-30): the other ways Home was sent to the top. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FeedSwitch02Test {
    // FEEDSWITCH02_A_CUSTOM_FEED_IS_ANOTHER_FEED_V1 + FEEDSWITCH02_OPENING_A_CUSTOM_FEED_ASKS_NO_SCROLL_V1
    @Test
    fun aCustomFeedAndBackToHomeLeaveHomesPlace() {
        val state = SubshellState(initialInteractionSideConfigured = true)
        val before = state.homeScrollToTopRequest

        // The side menu opens a custom feed at Home, then picks Home again.
        state.navigate(MainDestination.HOME)
        state.selectFeedSource(FeedSource.HOME, mainFeedShown = false)
        assertEquals(before, state.homeScrollToTopRequest)

        // Picking Home while Home itself shows still goes to the top.
        state.selectFeedSource(FeedSource.HOME, mainFeedShown = true)
        assertEquals(before + 1, state.homeScrollToTopRequest)
    }

    // FEEDSWITCH02_THE_SIGN_IN_LANDING_KEEPS_THE_PLACE_V1
    @Test
    fun theSignInLandingIsNotATapOnHome() {
        val state = SubshellState(initialInteractionSideConfigured = true)
        val before = state.homeScrollToTopRequest
        state.applyAuthenticatedMainFeedLanding(FeedSource.HOME)
        state.applyAuthenticatedMainFeedLanding(FeedSource.POPULAR)
        assertEquals(before, state.homeScrollToTopRequest)
    }

    // HOMERESELECT01_ONLY_THE_HOME_TAB_GOES_TO_THE_TOP_V1
    @Test
    fun onlyATapOnTheHomeTabGoesToTheTop() {
        val state = SubshellState(initialInteractionSideConfigured = true)
        val before = state.homeScrollToTopRequest
        // Links, shortcuts and account changes go to Home through navigate().
        state.navigate(MainDestination.HOME)
        state.navigate(MainDestination.HOME)
        // Leaving a custom feed with the Home tab is not a reselect either.
        state.tapMainTab(MainDestination.HOME, mainFeedShown = false)
        assertEquals(before, state.homeScrollToTopRequest)
        state.tapMainTab(MainDestination.HOME)
        assertEquals(before + 1, state.homeScrollToTopRequest)
    }
}
