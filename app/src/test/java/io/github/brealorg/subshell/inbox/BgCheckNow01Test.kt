package io.github.brealorg.subshell.inbox

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import androidx.work.WorkManager
import io.github.brealorg.subshell.communityposts.CommunityPostCheckScheduler
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.ui.SubshellSettings
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * BGCHECKNOW01_A_DEBUG_RUN_DOES_NOT_WAIT_15_MINUTES_V1: Developer tools and the adb broadcast start
 * each background check once, now, only while its periodic work is on for that account.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BgCheckNow01Test {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val alice = "reddit:redreader_compatibility:t2_alice"
    private val bob = "reddit:redreader_compatibility:t2_bob"

    @Before
    fun setUp() {
        ensureWorkManagerInitialized(context)
        val workManager = WorkManager.getInstance(context)
        listOf(INBOX_NOW, NEW_POSTS_NOW).forEach { workManager.cancelUniqueWork(it).result.get() }
        InboxBackgroundSyncScheduler.cancel(context)
        CommunityPostCheckScheduler.cancel(context)
    }

    private fun inboxNotifications(on: Boolean) {
        context.getSharedPreferences("subshell_preferences", Context.MODE_PRIVATE).edit()
            .putBoolean(SubshellSettings.INBOX_NOTIFICATIONS_ENABLED, on).commit()
    }

    private fun waiting(name: String) =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get()
            .count { it.state != WorkInfo.State.CANCELLED }

    @Test
    fun bothChecksStartNowForTheAccountTheyAreScheduledFor() {
        inboxNotifications(on = true)
        InboxBackgroundSyncScheduler.schedule(context, alice)
        CommunityPostCheckScheduler.schedule(context, alice)

        assertEquals(BackgroundChecksStarted(inbox = true, newPosts = true), runBackgroundChecksNow(context, alice))
        assertEquals(1, waiting(INBOX_NOW))
        assertEquals(1, waiting(NEW_POSTS_NOW))
    }

    @Test
    fun anotherAccountsScheduleIsNotRunForThisAccount() {
        inboxNotifications(on = true)
        InboxBackgroundSyncScheduler.schedule(context, bob)
        CommunityPostCheckScheduler.schedule(context, bob)

        assertEquals(BackgroundChecksStarted(inbox = false, newPosts = false), runBackgroundChecksNow(context, alice))
        assertEquals(0, waiting(INBOX_NOW))
        assertEquals(0, waiting(NEW_POSTS_NOW))
    }

    @Test
    fun inboxNotificationsOffStartNoInboxCheck() {
        inboxNotifications(on = false)
        InboxBackgroundSyncScheduler.schedule(context, alice)

        assertEquals(BackgroundChecksStarted(inbox = false, newPosts = false), runBackgroundChecksNow(context, alice))
        assertEquals(0, waiting(INBOX_NOW))
    }

    @Test
    fun aSecondTapWhileOneWaitsAddsNoSecondRun() {
        inboxNotifications(on = true)
        InboxBackgroundSyncScheduler.schedule(context, alice)
        CommunityPostCheckScheduler.schedule(context, alice)

        runBackgroundChecksNow(context, alice)
        runBackgroundChecksNow(context, alice)
        assertEquals(1, waiting(INBOX_NOW))
        assertEquals(1, waiting(NEW_POSTS_NOW))
    }

    private companion object {
        const val INBOX_NOW = "subshell-inbox-background-sync-now"
        const val NEW_POSTS_NOW = "subshell-community-post-check-now"
    }
}
