package io.github.brealorg.subshell

import android.app.Application
import androidx.work.Configuration
import io.github.brealorg.subshell.media.RemoteImageLoader

/**
 * ISSUE55_WORK_FROM_BEFORE_THE_RENAME_RUNS_V1: WorkManager is set up on demand with
 * [RenamedWorkerFactory], so work an older version stored under the old class names still runs.
 * The manifest leaves out WorkManager's own startup initializer for this.
 */
class SubshellApplication : Application(), Configuration.Provider {
    /**
     * ISSUE52_THE_STEP_AFTER_THE_RENAME_RUNS_AT_THE_FIRST_START_V1: the update's
     * MY_PACKAGE_REPLACED is lost when Android removes the app's task from Recents (the old
     * MainActivity name is gone) and kills the process it started for it (seen on the Pixel 6).
     * Every process start runs the one-time step too, off the main thread; its marker makes this
     * a single file check once done.
     */
    override fun onCreate() {
        super.onCreate()
        AfterTheRename.runOnceInTheBackground(this)
        // DIAGDETAIL02_A_DETAILED_LOG_IS_A_CHOICE_V1: the mode is read off the main thread; nothing
        // is recorded until it says on. DIAGDETAIL01_MEDIA_COUNTS_GIVE_THE_FAILURE_RATE_V1.
        io.github.brealorg.subshell.data.diagnostics.DetailedDiagnostics.install(this)
        io.github.brealorg.subshell.data.diagnostics.MediaOutcomeCounts.install(this)
        // WIKI03_SUBSHELL_STEPS_ASIDE_WHILE_THE_BROWSER_OPENS_V1
        io.github.brealorg.subshell.ui.components.restoreRedditLinkHandling(this)
        // ISSUE314_IMAGE_MEMORY_CACHES_FOLLOW_THE_DEVICE_V1
        val memoryClassMb = getSystemService(android.app.ActivityManager::class.java)?.memoryClass ?: 0
        if (memoryClassMb > 0) RemoteImageLoader.sizeMemoryCaches(memoryClassMb)
        // ISSUE318_A_COMMUNITY_IS_HIDDEN_BY_WHAT_IT_SAYS_IT_IS_V1: read lazily, off the first frame.
        val application = this
        io.github.brealorg.subshell.topics.CommunityTopics.store = {
            io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences.named(
                application,
                io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences.COMMUNITY_TOPICS_PREFERENCES_NAME,
            )
        }
        // CONTENTFILTERAUDIT01_A_FEED_READS_THE_TEXTS_WITHOUT_WAITING_V1: opened off the main
        // thread before the first feed filters with it.
        Thread({
            io.github.brealorg.subshell.topics.CommunityTopics.ensureLoaded()
            io.github.brealorg.subshell.topics.TopicSuggestionAnswers.ensureLoaded()
        }, "community-topics").apply {
            isDaemon = true
            start()
        }
        // INBOXCHANNELS01_AN_UPDATE_MOVES_THE_CHANNELS_AT_THE_FIRST_START_V1
        Thread({ bestEffort { io.github.brealorg.subshell.inbox.InboxNotificationChannels.moveFromTheSharedChannel(application) } }, "inbox-channels").apply {
            isDaemon = true
            start()
        }
    }

    // ISSUE314_IMAGE_MEMORY_IS_RELEASED_ON_TRIM_V1
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        RemoteImageLoader.onTrimMemory(level)
    }

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(RenamedWorkerFactory)
            .build()
}
