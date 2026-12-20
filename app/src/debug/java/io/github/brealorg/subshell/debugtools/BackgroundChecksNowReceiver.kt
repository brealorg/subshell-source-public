package io.github.brealorg.subshell.debugtools

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.brealorg.subshell.auth.AuthApplicationRuntimeFactory
import io.github.brealorg.subshell.inbox.runBackgroundChecksNow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * BGCHECKNOW01_A_DEBUG_RUN_DOES_NOT_WAIT_15_MINUTES_V1: debug builds only, and only from adb
 * (the receiver needs android.permission.DUMP, which the shell has and apps do not):
 *
 *   adb shell am broadcast -a io.github.brealorg.subshell.debug.RUN_BACKGROUND_CHECKS -p <package>
 *
 * Runs the Inbox and new-post checks now for the active account, as Developer tools does.
 */
class BackgroundChecksNowReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val outcome = try {
                val account = AuthApplicationRuntimeFactory.create(appContext)
                    .accountSessionDirectory
                    ?.hydratedSnapshot()
                    ?.activeAccountId
                if (account == null) {
                    "no_account"
                } else {
                    val started = runBackgroundChecksNow(appContext, account)
                    "inbox=${started.inbox} new_posts=${started.newPosts}"
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                "failed=${failure.javaClass.simpleName}"
            }
            Log.i(LOG_TAG, outcome)
            pending.resultData = outcome
            pending.finish()
        }
    }

    private companion object {
        const val ACTION = "io.github.brealorg.subshell.debug.RUN_BACKGROUND_CHECKS"
        const val LOG_TAG = "SubshellBgCheckNow"
    }
}
