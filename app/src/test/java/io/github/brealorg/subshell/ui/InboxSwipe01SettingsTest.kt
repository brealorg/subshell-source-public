package io.github.brealorg.subshell.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * INBOXSWIPE01_AN_INBOX_ROW_IS_SWIPED_AS_A_POST_IS_V1: Inbox swipes are on with the others
 * (left marks read, right dismisses or archives), are kept in the backup, and an older backup
 * without them gets the defaults.
 */
class InboxSwipe01SettingsTest {
    @Test
    fun inboxSwipesDefaultToReadAndSetAside() {
        val defaults = SubshellSettings()
        assertEquals(InboxSwipeAction.READ, defaults.inboxSwipeLeftAction)
        assertEquals(InboxSwipeAction.SET_ASIDE, defaults.inboxSwipeRightAction)
    }

    @Test
    fun inboxSwipesRoundTripAndAnOlderBackupGetsTheDefaults() {
        val configured = SubshellSettings(
            inboxSwipeLeftAction = InboxSwipeAction.NONE,
            inboxSwipeRightAction = InboxSwipeAction.READ,
        )
        assertEquals(configured, SubshellSettings.fromStorageMap(configured.toStorageMap()))

        val older = configured.toStorageMap() - setOf(
            SubshellSettings.INBOX_SWIPE_LEFT_ACTION,
            SubshellSettings.INBOX_SWIPE_RIGHT_ACTION,
        )
        val restored = SubshellSettings.fromStorageMap(older)
        assertEquals(InboxSwipeAction.READ, restored.inboxSwipeLeftAction)
        assertEquals(InboxSwipeAction.SET_ASIDE, restored.inboxSwipeRightAction)
    }
}
