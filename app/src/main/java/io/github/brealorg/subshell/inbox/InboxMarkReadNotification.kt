package io.github.brealorg.subshell.inbox

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.auth.AuthApplicationRuntimeFactory
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.auth.AuthInboxReadMutationResult
import io.github.brealorg.subshell.data.auth.AuthInboxReadMutationWriter
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxFailureKind
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxLoader
import io.github.brealorg.subshell.data.auth.AuthenticatedRedditInboxResult
import kotlin.coroutines.cancellation.CancellationException

/*
 * REFINE03_A_NOTIFICATION_CAN_MARK_ITS_ITEM_READ_V1: "Mark as read" on a reply, mention or message
 * notification, as Gmail's. The notification goes at once; the item is marked read on Reddit by a
 * worker through the same non-retrying writer the Inbox uses. A lost answer is read back from
 * Reddit's inbox, never sent again. The intent is immutable and sealed (account, item, tag, id), so
 * a holder of the action cannot point it at another item; with the app lock on, Android asks for
 * the device unlock first (12+), and before 12 the action is left out, as the Reply action is.
 */

private const val MARK_READ_ACCOUNT_EXTRA = "account"
private const val MARK_READ_ITEM_EXTRA = "item"
private const val MARK_READ_TAG_EXTRA = "tag"
private const val MARK_READ_ID_EXTRA = "notification_id"
private const val MARK_READ_SEAL_EXTRA = "seal"
private const val MARK_READ_SEAL_PURPOSE = "inbox-mark-read"
internal const val INBOX_MARK_READ_ACTION = "io.github.brealorg.subshell.action.INBOX_NOTIFICATION_MARK_READ"
private const val MARK_READ_LOG_TAG = "subshell-inbox-mark-read"

internal fun inboxMarkReadActionOrNull(
    context: Context,
    accountStableId: String,
    inboxItemId: String,
    notificationId: Int,
    appLockEnabled: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT,
): NotificationCompat.Action? {
    if (appLockEnabled && sdkInt < Build.VERSION_CODES.S) return null
    val tag = notificationAccountTag(accountStableId)
    val intent = Intent(context, InboxMarkReadReceiver::class.java)
        .setAction(INBOX_MARK_READ_ACTION)
        .putExtra(MARK_READ_ACCOUNT_EXTRA, accountStableId)
        .putExtra(MARK_READ_ITEM_EXTRA, inboxItemId)
        .putExtra(MARK_READ_TAG_EXTRA, tag)
        .putExtra(MARK_READ_ID_EXTRA, notificationId)
        .putExtra(
            MARK_READ_SEAL_EXTRA,
            NotificationLaunchKey.seal(context, MARK_READ_SEAL_PURPOSE, accountStableId, inboxItemId, tag, notificationId.toString()),
        )
    val pendingIntent = PendingIntent.getBroadcast(
        context,
        "inbox_mark_read:$accountStableId:$inboxItemId".hashCode(),
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    return NotificationCompat.Action.Builder(
        R.drawable.ic_notification_subshell,
        context.getString(R.string.all_mark_read),
        pendingIntent,
    )
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
        .setShowsUserInterface(false)
        .setAuthenticationRequired(appLockEnabled)
        .build()
}

/** Takes "Mark as read" from a notification: the notification goes, a worker tells Reddit. */
class InboxMarkReadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != INBOX_MARK_READ_ACTION) return
        val account = intent.getStringExtra(MARK_READ_ACCOUNT_EXTRA)?.trim()?.takeIf(String::isNotEmpty) ?: return
        val item = intent.getStringExtra(MARK_READ_ITEM_EXTRA)?.trim()?.takeIf(String::isNotEmpty) ?: return
        val tag = intent.getStringExtra(MARK_READ_TAG_EXTRA) ?: return
        val id = intent.getIntExtra(MARK_READ_ID_EXTRA, 0)
        val sealed = NotificationLaunchKey.sealMatches(
            context,
            intent.getStringExtra(MARK_READ_SEAL_EXTRA),
            MARK_READ_SEAL_PURPOSE,
            account,
            item,
            tag,
            id.toString(),
        )
        if (!sealed || tag != notificationAccountTag(account)) return
        bestEffort { NotificationManagerCompat.from(context.applicationContext).cancel(tag, id) }
        InboxMarkReadWork.enqueue(
            context.applicationContext,
            workDataOf(MARK_READ_ACCOUNT_EXTRA to account, MARK_READ_ITEM_EXTRA to item),
        )
    }
}

internal object InboxMarkReadWork {
    /** Replaced by tests, which do not run the worker. */
    var enqueue: (Context, Data) -> Unit = { context, input ->
        val name = "inbox-mark-read:${input.getString(MARK_READ_ACCOUNT_EXTRA)}:${input.getString(MARK_READ_ITEM_EXTRA)}"
        WorkManager.getInstance(context).enqueueUniqueWork(
            name,
            // One tap is one write; a second tap while the first waits adds nothing.
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<InboxMarkReadWorker>().setInputData(input).build(),
        )
    }
}

internal enum class InboxMarkReadOutcome { READ, NOT_READ, UNKNOWN_READ_BACK, SKIPPED }

/** Marks one notified item read on Reddit, for the account the notification belongs to. */
internal class InboxMarkReadWorker(
    appContext: Context,
    workerParameters: WorkerParameters,
) : CoroutineWorker(appContext, workerParameters) {
    override suspend fun doWork(): Result {
        val account = inputData.getString(MARK_READ_ACCOUNT_EXTRA) ?: return Result.success()
        val item = inputData.getString(MARK_READ_ITEM_EXTRA) ?: return Result.success()
        val outcome = try {
            val runtime = AuthApplicationRuntimeFactory.create(applicationContext)
            if (inboxWorkerAccountSignedIn(runtime.accountSessionDirectory, account) != true) {
                InboxMarkReadOutcome.SKIPPED
            } else {
                markNotifiedItemRead(account, item, runtime.redditInboxLoader, runtime.inboxReadMutationWriter)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.d(MARK_READ_LOG_TAG, "failed ${error.javaClass.simpleName}")
            InboxMarkReadOutcome.NOT_READ
        }
        Log.d(MARK_READ_LOG_TAG, "outcome=${outcome.name.lowercase()}")
        return Result.success()
    }
}

/**
 * The item as last stored (its conversation decides which ids are marked), marked read once. An
 * answer that never came back is read back from Reddit's inbox; nothing is sent twice.
 */
internal suspend fun markNotifiedItemRead(
    account: String,
    itemId: String,
    loader: AuthenticatedRedditInboxLoader?,
    writer: AuthInboxReadMutationWriter?,
): InboxMarkReadOutcome {
    if (loader == null || writer == null) return InboxMarkReadOutcome.SKIPPED
    val stored = (loader.cached(account) as? AuthenticatedRedditInboxResult.Loaded)
        ?.snapshot?.items?.firstOrNull { it.id == itemId }
        ?: (loader.synchronize(account) as? AuthenticatedRedditInboxResult.Loaded)
            ?.snapshot?.items?.firstOrNull { it.id == itemId }
        ?: return InboxMarkReadOutcome.SKIPPED
    if (!stored.unread) return InboxMarkReadOutcome.READ
    return when (val result = writer.markRead(account, stored)) {
        is AuthInboxReadMutationResult.Applied -> InboxMarkReadOutcome.READ
        AuthInboxReadMutationResult.AuthorizationRequired -> InboxMarkReadOutcome.NOT_READ
        is AuthInboxReadMutationResult.Failed ->
            if (result.kind == AuthenticatedRedditInboxFailureKind.TRANSPORT ||
                (result.kind == AuthenticatedRedditInboxFailureKind.HTTP && (result.details?.httpStatusCode ?: 0) >= 500)
            ) {
                // Outcome unknown: Reddit's inbox says whether it was taken; the store follows it.
                val readBack = (loader.synchronize(account) as? AuthenticatedRedditInboxResult.Loaded)
                    ?.snapshot?.items?.firstOrNull { it.id == itemId }
                if (readBack != null && !readBack.unread) InboxMarkReadOutcome.READ else InboxMarkReadOutcome.UNKNOWN_READ_BACK
            } else {
                InboxMarkReadOutcome.NOT_READ
            }
    }
}
