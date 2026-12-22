package io.github.brealorg.subshell.export

import io.github.brealorg.subshell.ui.UiText
import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.brealorg.subshell.BuildConfig
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.auth.AuthApplicationRuntimeFactory
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.auth.reddit.RedditDataExportAccess
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** What Settings › Accounts shows under "Export your Reddit data". */
internal sealed interface RedditDataExportStatus {
    data object Waiting : RedditDataExportStatus
    data class Running(val done: Int, val total: Int) : RedditDataExportStatus
    data class Saved(val location: String, val items: Int, val incompleteLists: Int) : RedditDataExportStatus
    data class Failed(val reason: RedditExportFailure) : RedditDataExportStatus
}

internal object RedditDataExportScheduler {
    /**
     * EXPORTREVIEW01_EACH_ACCOUNT_EXPORTS_ON_ITS_OWN_V1: one unique work per account. With
     * one name for all, account B's export was dropped by KEEP while A's ran or waited,
     * and B's row said "Exporting…" for nothing.
     */
    fun workName(accountStableId: String): String = "$REDDIT_EXPORT_UNIQUE_WORK:$accountStableId"

    fun enqueue(context: Context, accountStableId: String) {
        val request = OneTimeWorkRequest.Builder(RedditDataExportWorker::class.java)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(Data.Builder().putString(KEY_ACCOUNT, accountStableId).build())
            .build()
        // A second tap while this account's export runs leaves that one running.
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(workName(accountStableId), ExistingWorkPolicy.KEEP, request)
    }

    /** REFINE05_THE_EXPORT_ROW_STOPS_OR_OPENS_THE_FILE_V1: the worker takes its progress notification away. */
    fun cancel(context: Context, accountStableId: String) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(workName(accountStableId))
    }

    /** The newest export of [accountStableId]; nothing while WorkManager is not there (tests). */
    fun status(context: Context, accountStableId: String): Flow<RedditDataExportStatus?> {
        val workManager = try {
            WorkManager.getInstance(context.applicationContext)
        } catch (_: IllegalStateException) {
            return flowOf(null)
        }
        return workManager.getWorkInfosForUniqueWorkFlow(workName(accountStableId)).map { infos ->
            exportStatusOf(infos, accountStableId)
        }
    }
}

/**
 * REFINE05_THE_EXPORT_ROW_STOPS_OR_OPENS_THE_FILE_V1: the unique name also keeps finished runs, in
 * no set order; the last one was taken, so a new export could show as not started (and could not
 * be stopped) while it ran. One that waits or runs is the one shown.
 */
internal fun exportStatusOf(infos: List<WorkInfo>, accountStableId: String): RedditDataExportStatus? =
    (infos.firstOrNull { !it.state.isFinished } ?: infos.lastOrNull())?.toExportStatus(accountStableId)

internal fun WorkInfo.toExportStatus(accountStableId: String): RedditDataExportStatus? {
    val data = if (state.isFinished) outputData else progress
    val account = data.getString(KEY_ACCOUNT)
    if (account != null && account != accountStableId) return null
    return when (state) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> RedditDataExportStatus.Waiting
        WorkInfo.State.RUNNING -> RedditDataExportStatus.Running(
            done = data.getInt(KEY_DONE, 0),
            total = data.getInt(KEY_TOTAL, RedditExportList.entries.size),
        )
        WorkInfo.State.SUCCEEDED -> {
            if (account == null) return null
            val location = data.getString(KEY_LOCATION)
            if (location != null) {
                RedditDataExportStatus.Saved(
                    location = location,
                    items = data.getInt(KEY_ITEMS, 0),
                    incompleteLists = data.getInt(KEY_INCOMPLETE, 0),
                )
            } else {
                RedditDataExportStatus.Failed(RedditExportFailure.fromStored(data.getString(KEY_MESSAGE)))
            }
        }
        WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> null
    }
}

internal class RedditDataExportWorker(
    appContext: Context,
    workerParameters: WorkerParameters,
) : CoroutineWorker(appContext, workerParameters) {
    override suspend fun doWork(): Result {
        val account = inputData.getString(KEY_ACCOUNT)?.trim()?.takeIf(String::isNotEmpty)
            ?: return Result.success()
        val notifications = RedditDataExportNotifications(applicationContext, account)
        fun failed(reason: RedditExportFailure): Result {
            notifications.failed(reason)
            return Result.success(exportFailureData(account, reason))
        }
        val runtime = runCatching { AuthApplicationRuntimeFactory.create(applicationContext) }.getOrNull()
        val reader = runtime?.redditDataExportReader ?: return failed(RedditExportFailure.NOT_AVAILABLE)
        val username = try {
            runtime.accountSessionDirectory?.hydratedSnapshot()?.accounts?.firstOrNull { candidate ->
                candidate.stableId == account && candidate.source == AccountSessionSource.AUTHENTICATED
            }?.username
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return failed(RedditExportFailure.SIGN_IN)
        val access = when (val opened = reader.open(account)) {
            is RedditDataExportAccess.Granted -> opened
            RedditDataExportAccess.SignInRequired -> return failed(RedditExportFailure.SIGN_IN)
            RedditDataExportAccess.Unavailable -> return failed(RedditExportFailure.NO_TOKEN)
        }
        val startedAt = SystemClock.elapsedRealtime()
        return Result.success(
            runRedditExportJob(
                account = account,
                username = username,
                access = access,
                notifier = notifications,
                staged = File(File(applicationContext.cacheDir, "export").apply { mkdirs() }, "export-${exportStagingName(account)}.zip"),
                save = { staged, displayName -> saveToDownloads(applicationContext, staged, displayName) },
                today = LocalDate.now(ZoneOffset.UTC),
                timeLeft = {
                    SystemClock.elapsedRealtime() - startedAt < REDDIT_EXPORT_TIME_LIMIT_MINUTES * 60_000L
                },
                pause = { delay(REDDIT_EXPORT_REQUEST_SPACING_MS) },
                setProgress = { data -> setProgressAsync(data) },
            ),
        )
    }
}

/** What the export tells the reader while it runs and when it ends. */
internal interface RedditExportNotifier {
    fun progress(done: Int, total: Int)
    fun saved(location: String, run: RedditExportRun)
    fun failed(reason: RedditExportFailure)
    fun cancel()
}

/**
 * Reads, writes and saves one export and returns the work's output. EXPORTREVIEW01_
 * A_STOPPED_EXPORT_LEAVES_NO_PROGRESS_BEHIND_V1: an export that throws (a full disk
 * while the ZIP is written, anything unexpected) ends as a stored failure with a
 * notification, and one that is stopped takes its ongoing progress notification away;
 * before, both left "Exporting… 3 of 11" in the shade for good and the row idle.
 */
internal suspend fun runRedditExportJob(
    account: String,
    username: String,
    access: RedditDataExportAccess.Granted,
    notifier: RedditExportNotifier,
    staged: File,
    save: suspend (staged: File, displayName: String) -> String?,
    today: LocalDate,
    timeLeft: () -> Boolean,
    pause: suspend () -> Unit,
    setProgress: (Data) -> Unit,
    exportedAtEpochSeconds: Long = System.currentTimeMillis() / 1000L,
): Data {
    fun failed(reason: RedditExportFailure): Data {
        notifier.failed(reason)
        return exportFailureData(account, reason)
    }
    val displayName = "subshell-reddit-export-u_$username-$today.zip"
    try {
        val run = staged.outputStream().buffered().use { output ->
            runRedditDataExport(
                username = username,
                grantedScopes = access.grantedScopes,
                fetch = access.fetch,
                pause = pause,
                output = output,
                exportedAtEpochSeconds = exportedAtEpochSeconds,
                appVersion = BuildConfig.VERSION_NAME,
                progress = { done, total ->
                    notifier.progress(done, total)
                    setProgress(
                        Data.Builder()
                            .putString(KEY_ACCOUNT, account)
                            .putInt(KEY_DONE, done)
                            .putInt(KEY_TOTAL, total)
                            .build(),
                    )
                },
                timeLeft = timeLeft,
            )
        }
        if (run.items == 0 && run.incomplete.isNotEmpty()) return failed(RedditExportFailure.NOTHING_READ)
        val location = save(staged, displayName) ?: return failed(RedditExportFailure.NOT_SAVED)
        notifier.saved(location, run)
        return Data.Builder()
            .putString(KEY_ACCOUNT, account)
            .putString(KEY_LOCATION, location)
            .putInt(KEY_ITEMS, run.items)
            .putInt(KEY_INCOMPLETE, run.incomplete.size)
            .build()
    } catch (cancelled: CancellationException) {
        notifier.cancel()
        throw cancelled
    } catch (_: Exception) {
        return failed(RedditExportFailure.STOPPED)
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { staged.delete() }
    }
}

private fun exportFailureData(account: String, reason: RedditExportFailure): Data =
    Data.Builder().putString(KEY_ACCOUNT, account).putString(KEY_MESSAGE, reason.key).build()

/**
 * The ZIP goes to Downloads/subshell like a saved video; before Android 10 a
 * worker cannot ask for the storage grant, so it goes to Subshell's own
 * Downloads folder and the location says so.
 */
private suspend fun saveToDownloads(context: Context, staged: File, displayName: String): String? =
    withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/subshell")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val destination = try {
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return@withContext null
            try {
                val written = resolver.openOutputStream(destination, "w")?.use { output ->
                    staged.inputStream().use { input -> input.copyTo(output) }
                    true
                } == true
                if (!written) {
                    resolver.delete(destination, null, null)
                    return@withContext null
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(destination, values, null, null)
                // EXPORTREVIEW01_THE_SAVED_NAME_IS_THE_STORED_ONE_V1: a second export the same
                // day is stored as "… (1).zip"; the location names the file Android kept.
                val stored = runCatching {
                    resolver.query(destination, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0) else null
                    }
                }.getOrNull()?.takeIf(String::isNotBlank) ?: displayName
                "Downloads/subshell/$stored"
            } catch (cancelled: CancellationException) {
                resolver.delete(destination, null, null)
                throw cancelled
            } catch (_: Exception) {
                resolver.delete(destination, null, null)
                null
            }
        } else {
            val directory = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return@withContext null
            val target = File(directory, displayName)
            try {
                staged.copyTo(target, overwrite = true)
                target.absolutePath
            } catch (cancelled: CancellationException) {
                target.delete()
                throw cancelled
            } catch (_: Exception) {
                target.delete()
                null
            }
        }
    }

/** Progress while the lists are read, then where the file is; silent without permission. */
internal class RedditDataExportNotifications(
    context: Context,
    // One notification per account (the tag), so two accounts' exports do not share one.
    private val accountStableId: String,
) : RedditExportNotifier {
    private val appContext = context.applicationContext

    override fun progress(done: Int, total: Int) {
        post(
            NotificationCompat.Builder(appContext, REDDIT_EXPORT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_subshell)
                .setContentTitle(appContext.getString(R.string.export_notification_running))
                .setContentText(appContext.getString(R.string.export_lists_done, done, total))
                .setProgress(total, done, total == 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true),
        )
    }

    override fun saved(location: String, run: RedditExportRun) {
        val text = exportSavedText(location, run.items, run.incomplete.size).resolve(appContext)
        post(
            NotificationCompat.Builder(appContext, REDDIT_EXPORT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_subshell)
                .setContentTitle(appContext.getString(R.string.export_notification_saved))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(
                    PendingIntent.getActivity(
                        appContext,
                        0,
                        Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .setAutoCancel(true),
        )
    }

    override fun failed(reason: RedditExportFailure) {
        val message = appContext.getString(reason.textRes)
        post(
            NotificationCompat.Builder(appContext, REDDIT_EXPORT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_subshell)
                .setContentTitle(appContext.getString(R.string.export_notification_failed))
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setAutoCancel(true),
        )
    }

    override fun cancel() {
        NotificationManagerCompat.from(appContext).cancel(accountStableId, REDDIT_EXPORT_NOTIFICATION_ID)
    }

    @SuppressLint("MissingPermission") // canPost checks it.
    private fun post(builder: NotificationCompat.Builder) {
        if (!canPost()) return
        ensureChannel()
        NotificationManagerCompat.from(appContext).notify(accountStableId, REDDIT_EXPORT_NOTIFICATION_ID, builder.build())
    }

    private fun canPost(): Boolean {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(REDDIT_EXPORT_CHANNEL_ID, appContext.getString(R.string.export_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = appContext.getString(R.string.export_channel_description)
            },
        )
    }
}

internal fun exportSavedText(location: String, items: Int, incompleteLists: Int): UiText {
    val saved = UiText.Plural(R.plurals.export_items_saved, items, items, location)
    return if (incompleteLists > 0) {
        UiText.Resource(
            R.string.export_saved_with_incomplete,
            saved,
            UiText.Plural(R.plurals.export_lists_incomplete, incompleteLists, incompleteLists),
        )
    } else {
        saved
    }
}

/**
 * TRANSLATE14_EXPORT_FAILURE_IS_STORED_AS_A_KEY_V1: the worker stores [key], and the
 * reader shows [textRes] in the reader's language. Exports before this stored the
 * English sentence ([legacyText]); it is still recognised.
 */
internal enum class RedditExportFailure(val key: String, @androidx.annotation.StringRes val textRes: Int, val legacyText: String) {
    SIGN_IN("sign_in", R.string.export_failed_sign_in, "Sign in to Reddit with this account again, then export."),
    NO_TOKEN("no_token", R.string.export_failed_no_token, "Couldn't reach Reddit to start the export. Try again later."),
    NOTHING_READ("nothing_read", R.string.export_failed_nothing_read, "Reddit didn't answer for any list. Try again later."),
    NOT_SAVED("not_saved", R.string.export_failed_not_saved, "Couldn't save the file to Downloads."),
    NOT_AVAILABLE("not_available", R.string.export_failed_not_available, "Export isn't available with this sign-in."),
    STOPPED("stopped", R.string.export_failed_stopped, ""),
    ;

    companion object {
        fun fromStored(stored: String?): RedditExportFailure =
            entries.firstOrNull { it.key == stored || (it.legacyText.isNotEmpty() && it.legacyText == stored) } ?: NOT_SAVED
    }
}
internal const val REDDIT_EXPORT_CHANNEL_ID = "subshell_data_export"
internal const val REDDIT_EXPORT_UNIQUE_WORK = "subshell-reddit-data-export"
private const val REDDIT_EXPORT_NOTIFICATION_ID = 26_502

// About 85 requests a minute, under Reddit's 100.
private const val REDDIT_EXPORT_REQUEST_SPACING_MS = 700L
private const val KEY_ACCOUNT = "account"
private const val KEY_DONE = "done"
private const val KEY_TOTAL = "total"
private const val KEY_LOCATION = "location"
private const val KEY_ITEMS = "items"
private const val KEY_INCOMPLETE = "incomplete"
private const val KEY_MESSAGE = "message"

/**
 * SECHARDEN03_EACH_ACCOUNT_STAGES_ITS_OWN_EXPORT_V1 (security audit run 1, h12): two accounts whose
 * ids share a String.hashCode would have shared one staging file; a digest keeps them apart.
 */
internal fun exportStagingName(accountStableId: String): String =
    java.security.MessageDigest.getInstance("SHA-256")
        .digest(accountStableId.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }
        .take(32)
