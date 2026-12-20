package io.github.brealorg.subshell.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SETTINGSMAP01 (owner 2026-11-29, "ta hele kartet"): rows sit on the page a reader would
 * look on. The app lock left Feeds & content, notifications left Comments, the video player
 * got its own page under Media & links, and Advanced is a debug area.
 */
class SettingsMap01Test {
    private fun pagesShowing(key: String): Set<SettingsDestination> {
        val section = settingsSearchEntries.single { it.key == key }.section
        return SettingsDestination.entries.filterTo(linkedSetOf()) { section in it.legacySections }
    }

    @Test
    fun everyMovedRowIsOnItsNewPageOnly() {
        val expected = mapOf(
            // SETTINGSMAP01_PRIVACY_AND_SECURITY_IS_ITS_OWN_AREA_V1
            SettingsDestination.PRIVACY to listOf(
                "app-lock", "app-lock-delay", "app-lock-notifications",
                "hidden-subscriptions-device-unlock",
            ),
            // SETTINGSMAP01_NOTIFICATIONS_ARE_THEIR_OWN_AREA_V1
            SettingsDestination.NOTIFICATIONS to listOf(
                "notifications", "notification-types", "new-post-notifications",
            ),
            // SETTINGSMAP01_SENSITIVE_CONTENT_IS_ONE_SECTION_V1, and Languages beside Content filters
            SettingsDestination.FEEDS to listOf(
                "show-nsfw-posts", "show-nsfw-media", "sensitive-media-previews",
            ),
            // SETTINGSREVIEW02_A_SECTION_BELONGS_TO_THE_PAGE_THAT_DRAWS_IT_V1
            SettingsDestination.CONTENT_FILTERS to listOf("shown-languages", "filtered-posts-summary"),
            // SETTINGSMAP01_VIDEO_IS_A_PAGE_UNDER_MEDIA_V1
            SettingsDestination.VIDEO to listOf(
                "media-muted", "video-quality-wifi", "video-technical-details", "video-double-tap-seek",
                "video-pinch-to-zoom", "video-picture-in-picture", "landscape-volume-gesture",
            ),
            SettingsDestination.NAVIGATION to listOf(
                "navigation-labels", "scroll-position-indicator", "back-twice-to-exit",
                "launcher-shortcuts", "tablet-layout-mode", "search-keyboard",
            ),
            SettingsDestination.APPEARANCE to listOf("subreddit-labels"),
            SettingsDestination.ACCOUNTS to listOf("reddit-favorite-sync"),
            // SETTINGSMAP01_LINKS_AND_SHARING_SIT_TOGETHER_V1
            SettingsDestination.MEDIA to listOf("share-into-subshell", "reddit-link-handling", "clean-links"),
        )
        expected.forEach { (page, keys) ->
            keys.forEach { key -> assertEquals(key, setOf(page), pagesShowing(key)) }
        }
    }

    @Test
    fun everySearchSectionIsShownOnOnePageOrOnlyBySearch() {
        // Backup & restore, Updates and Help & about are pages of their own; search finds their rows.
        val searchOnly = setOf("Backup & restore", "About", "Diagnostics", "Usage")
        settingsSearchEntries.map { it.section }.distinct().forEach { section ->
            val owners = SettingsDestination.entries.filter { section in it.legacySections }
            if (section in searchOnly) {
                assertTrue(section, owners.isEmpty())
            } else {
                assertEquals(section, 1, owners.size)
            }
        }
    }

    // SETTINGSMAP01_ADVANCED_IS_A_DEBUG_AREA_V1: in a release build it held only Diagnostics.
    // DIAGNOSTICSAREA01_DIAGNOSTICS_IS_A_SETTINGS_AREA_V1: Diagnostics is an area after Backup.
    @Test
    fun aReleaseBuildListsThirteenAreasWithDiagnosticsAndWithoutAdvanced() {
        assertEquals(
            listOf(
                SettingsDestination.ACCOUNTS,
                SettingsDestination.APPEARANCE,
                SettingsDestination.NAVIGATION,
                SettingsDestination.FEEDS,
                SettingsDestination.MEDIA,
                SettingsDestination.COMMENTS,
                SettingsDestination.NOTIFICATIONS,
                SettingsDestination.PRIVACY,
                SettingsDestination.USAGE,
                SettingsDestination.BACKUP,
                SettingsDestination.DIAGNOSTICS,
                SettingsDestination.UPDATES,
                SettingsDestination.ABOUT,
            ),
            settingsRootDestinationsFor(debug = false),
        )
        assertFalse("Diagnostics" in SettingsDestination.ADVANCED.legacySections)
    }

    @Test
    fun theVideoPageReturnsToMediaAndHelpReturnsToTheList() {
        assertEquals(
            SettingsDestination.MEDIA,
            settingsDestinationBackTarget(SettingsDestination.VIDEO, SettingsDestination.MEDIA),
        )
        // DIAGNOSTICSAREA01_DIAGNOSTICS_IS_A_SETTINGS_AREA_V1: an area goes back to the list.
        assertEquals(
            SettingsDestination.ROOT,
            settingsDestinationBackTarget(SettingsDestination.DIAGNOSTICS, SettingsDestination.ROOT),
        )
        assertEquals(SettingsDestination.ROOT, settingsDestinationParent(SettingsDestination.DIAGNOSTICS))
        assertEquals(
            SettingsDestination.ROOT,
            settingsDestinationBackTarget(SettingsDestination.ABOUT, SettingsDestination.ABOUT),
        )
    }
}
