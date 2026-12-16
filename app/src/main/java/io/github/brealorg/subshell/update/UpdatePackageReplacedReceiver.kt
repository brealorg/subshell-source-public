package io.github.brealorg.subshell.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.brealorg.subshell.BuildConfig
import io.github.brealorg.subshell.bestEffort

internal class UpdatePackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        // ISSUE52: the one-time step after the rename reads and writes files, so it runs
        // off the main thread; goAsync keeps the broadcast (and the process) until it is done.
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val pending = goAsync()
            val appContext = context.applicationContext
            Thread({
                try {
                    io.github.brealorg.subshell.AfterTheRename.runOnce(appContext)
                } finally {
                    pending.finish()
                }
            }, "subshell-after-the-rename-update").start()
        }
        handle(context, intent)
    }

    // STEP3_UPDATE_RUNTIME_FENCE_IS_A_PARAMETER_V1: the release fence and the
    // version are defaults; a test passes its own.
    internal fun handle(
        context: Context,
        intent: Intent,
        runtimeEnabled: Boolean = UpdateRuntimePolicy.enabled(BuildConfig.APPLICATION_ID, BuildConfig.DEBUG),
        versionCode: Int = BuildConfig.VERSION_CODE,
        widgetRefresh: (Context) -> Unit = io.github.brealorg.subshell.widget.SubshellWidgets::requestRefresh,
        versionName: String = BuildConfig.VERSION_NAME,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val appContext = context.applicationContext
        // APPLOCKAUDIT01_A_FINISHED_UPDATE_LEAVES_NO_COPY_V1 (and its question, if one was shown).
        bestEffort { discardUpdateCopies(appContext) }
        bestEffort { UpdateNotificationCenter.cancelConfirmation(appContext) }
        // SECHARDEN01_WIDGETS_ARE_DRAWN_AGAIN_AFTER_AN_UPDATE_V1 (security audit run 1): rows an
        // older version drew carry no seal (SECLEAD01) and only open the app until redrawn.
        bestEffort { widgetRefresh(appContext) }
        val store = UpdateStateStore(appContext)
        // REFINE04_A_FINISHED_SELF_UPDATE_SAYS_SO_V1: Android closed the app to install it, often
        // without a question now; a notification says it is done and opens the app again. Only
        // Subshell's own commit (release builds) leaves the mark.
        if (store.takeSelfInstallCommitted(nowEpochMillis)) {
            bestEffort { UpdateNotificationCenter.postInstalled(appContext, versionName) }
        }
        if (!runtimeEnabled) return

        store.recordPackageReplaced(versionCode)
        UpdateCheckScheduler.schedule(appContext, runtimeEnabled)
    }
}
