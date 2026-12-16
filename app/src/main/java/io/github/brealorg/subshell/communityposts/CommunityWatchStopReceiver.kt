package io.github.brealorg.subshell.communityposts

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.normalizeRedditCommunityName
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.inbox.NotificationLaunchKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * REFINE03_A_WATCHED_COMMUNITY_IS_TURNED_OFF_FROM_ITS_NOTIFICATION_V1: "Turn off for r/x" on a
 * watched community's new-post or new-comment notification stops watching it, as "Stop following"
 * does for a followed post. Sealed like every other intent of ours; nothing is sent to Reddit
 * (watching is Subshell's own). The community's notifications go with it.
 */
class CommunityWatchStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val account = intent.getStringExtra(ACCOUNT_EXTRA) ?: return
        val community = intent.getStringExtra(COMMUNITY_EXTRA) ?: return
        if (!NotificationLaunchKey.sealMatches(context, intent.getStringExtra(SEAL_EXTRA), SEAL_PURPOSE, account, community)) return
        val appContext = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                bestEffort { stopWatchingFromNotification(appContext, account, community) }
            } finally {
                pending?.finish()
            }
        }
    }

    internal companion object {
        private const val ACCOUNT_EXTRA = "account"
        private const val COMMUNITY_EXTRA = "community"
        private const val SEAL_EXTRA = "seal"
        private const val SEAL_PURPOSE = "community-watch-stop"

        fun intent(context: Context, account: String, community: String): Intent =
            Intent(context, CommunityWatchStopReceiver::class.java)
                .putExtra(ACCOUNT_EXTRA, account)
                .putExtra(COMMUNITY_EXTRA, community)
                .putExtra(SEAL_EXTRA, NotificationLaunchKey.seal(context, SEAL_PURPOSE, account, community))

        fun pendingIntent(context: Context, account: String, community: String): PendingIntent =
            PendingIntent.getBroadcast(
                context.applicationContext,
                "community_watch_stop:$account:${community.lowercase()}".hashCode(),
                intent(context.applicationContext, account, community),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
    }
}

/** Signals a running app that a notification changed an account's watched communities. */
internal object WatchedCommunityChanges {
    private val mutableRevision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = mutableRevision.asStateFlow()

    fun changed() {
        mutableRevision.value += 1L
    }
}

/** Removes [community] from [account]'s watched communities; true when it was watched. */
internal fun stopWatchingFromNotification(context: Context, account: String, community: String): Boolean {
    val name = runCatching { normalizeRedditCommunityName(community) }.getOrNull() ?: return false
    val current = readWatchedCommunityNames(context, account) ?: return false
    CommunityPostNotificationCenter.cancelCommunity(context, account, name)
    if (name !in current) return false
    val updated = current - name
    val preferences = SealedKeysPreferences.of(context)
    preferences.edit {
        if (updated.isEmpty()) {
            remove(communityPostWatchPreferenceKey(account))
        } else {
            putStringSet(communityPostWatchPreferenceKey(account), updated.toSet())
        }
    }
    WatchedCommunityChanges.changed()
    return true
}
