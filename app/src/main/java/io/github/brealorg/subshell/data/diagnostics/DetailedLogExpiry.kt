package io.github.brealorg.subshell.data.diagnostics

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import io.github.brealorg.subshell.bestEffort
import java.util.concurrent.TimeUnit

/*
 * REVIEW114_A_DAYS_LOG_GOES_WHEN_ITS_DAY_ENDS_V1 (review of everything since 1.0.14): a log turned
 * on for 24 hours was turned off and deleted only when the app next read its mode (an entry, the
 * Diagnostics page, a process start), so it stayed on the phone past its day while the app was
 * not used. One job, due when the day ends, reads the mode, which turns it off and deletes it.
 */
internal object DetailedLogExpiry {
    internal const val WORK_NAME = "detailed-log-expiry"

    /** After "Turn on for 24 hours": the job runs when the day ends. */
    fun schedule(context: Context, untilEpochMs: Long, nowEpochMs: Long = System.currentTimeMillis()) {
        bestEffort {
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<DetailedLogExpiryWorker>()
                    .setInitialDelay((untilEpochMs - nowEpochMs).coerceAtLeast(0L), TimeUnit.MILLISECONDS)
                    .build(),
            )
        }
    }

    /** Turned off or kept on: no day to end. */
    fun cancel(context: Context) {
        bestEffort { WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_NAME) }
    }
}

internal class DetailedLogExpiryWorker(
    context: Context,
    parameters: WorkerParameters,
) : Worker(context, parameters) {
    override fun doWork(): Result {
        // state() turns a day that has passed off and deletes it with its staged copies.
        DetailedDiagnostics.log()?.let { DetailedDiagnostics.refresh() }
            ?: DetailedDiagnosticLog.of(applicationContext).state()
        return Result.success()
    }
}
