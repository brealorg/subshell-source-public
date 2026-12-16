package io.github.brealorg.subshell.offline

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.auth.AuthApplicationRuntimeFactory
import io.github.brealorg.subshell.data.RedditFeedSort
import io.github.brealorg.subshell.data.RedditListingTimePeriod
import io.github.brealorg.subshell.data.RedditMainFeed
import io.github.brealorg.subshell.data.auth.OfflineReadTarget
import io.github.brealorg.subshell.inbox.inboxWorkerAccountSignedIn
import io.github.brealorg.subshell.media.RemoteImageLoader
import io.github.brealorg.subshell.model.Post
import io.github.brealorg.subshell.model.feedImageUri
import kotlin.coroutines.cancellation.CancellationException

/** ISSUE265_SAVE_FOR_OFFLINE_V1 (owner 2026-10-27): the top 50 posts of the feed. */
internal const val OFFLINE_SAVE_POST_COUNT = 50

/** What a save by hand says when it is done. */
internal data class OfflineSaveRun(
    val posts: Int,
    val threads: Int,
    val images: Int,
    val feedFailed: Boolean,
)

/**
 * Every image of a post shown in its card or gallery; videos are not saved (owner).
 * ISSUE312_FEED_IMAGES_USE_REDDITS_SCALED_COPIES_V1 (owner: "the feed copy"):
 * the copy the card shows for [targetWidthPx]; the viewer falls back to it offline.
 */
internal fun offlineImageUris(post: Post, targetWidthPx: Int): List<String> = buildList {
    post.feedImageUri(targetWidthPx)?.takeIf(String::isNotBlank)?.let(::add)
    post.gallery.forEach { item -> item.feedImageUri(targetWidthPx)?.takeIf(String::isNotBlank)?.let(::add) }
}.distinct()

internal object OfflineSaveScheduler {
    fun enqueue(
        context: Context,
        accountStableId: String,
        mainFeed: RedditMainFeed,
        sort: RedditFeedSort,
        timePeriod: RedditListingTimePeriod,
        includeNsfw: Boolean,
    ) {
        val request = OneTimeWorkRequest.Builder(OfflineSaveWorker::class.java)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(
                Data.Builder()
                    .putString(INPUT_ACCOUNT, accountStableId)
                    .putString(INPUT_FEED, mainFeed.name)
                    .putString(INPUT_SORT, sort.name)
                    .putString(INPUT_TIME_PERIOD, timePeriod.name)
                    .putBoolean(INPUT_INCLUDE_NSFW, includeNsfw)
                    .build(),
            )
            .addTag(OFFLINE_SAVE_TAG)
            .build()
        // A second tap while a save runs starts it again for the feed shown now.
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(OFFLINE_SAVE_UNIQUE_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    /**
     * REFINE03_A_COMMUNITY_OR_CUSTOM_FEED_IS_SAVED_FROM_ITS_MENU_V1: the same save by hand for a
     * community or a custom feed (Hot, as the nightly save reads them).
     */
    fun enqueueSource(context: Context, accountStableId: String, source: OfflineSource, includeNsfw: Boolean) {
        if (source.kind == OfflineSourceKind.MAIN_FEED) return
        val request = OneTimeWorkRequest.Builder(OfflineSaveWorker::class.java)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(
                Data.Builder()
                    .putString(INPUT_ACCOUNT, accountStableId)
                    .putString(INPUT_SOURCE_KIND, source.kind.name)
                    .putString(INPUT_SOURCE_ID, source.id)
                    .putString(INPUT_SOURCE_LABEL, source.label)
                    .putBoolean(INPUT_INCLUDE_NSFW, includeNsfw)
                    .build(),
            )
            .addTag(OFFLINE_SAVE_TAG)
            .build()
        // OFFLINEREVIEW02_A_SAVE_BY_HAND_LEAVES_THE_OTHERS_RUNNING_V1: each source its own work, so
        // saving r/b does not stop r/a's save half way; a second tap on the same source starts it again.
        WorkManager.getInstance(context.applicationContext)
            .enqueueUniqueWork(offlineSourceSaveWork(accountStableId, source), ExistingWorkPolicy.REPLACE, request)
    }
}

internal fun offlineSourceSaveWork(accountStableId: String, source: OfflineSource): String =
    "$OFFLINE_SAVE_UNIQUE_WORK:$accountStableId:${source.key}"

/** What a save by hand reads and lists itself as, from its input; null for an input this version does not know. */
internal fun offlineSaveTargetOf(input: Data): Pair<OfflineReadTarget, OfflineSource>? {
    val kind = enumOrNull<OfflineSourceKind>(input.getString(INPUT_SOURCE_KIND))
    val id = input.getString(INPUT_SOURCE_ID)?.trim()?.takeIf(String::isNotEmpty)
    if (kind != null && id != null) {
        val target = when (kind) {
            OfflineSourceKind.COMMUNITY -> OfflineReadTarget(communityName = id)
            OfflineSourceKind.CUSTOM_FEED -> OfflineReadTarget(customFeedPath = id)
            OfflineSourceKind.MAIN_FEED -> return null
        }
        val source = OfflineSource(
            kind = kind,
            id = id,
            label = input.getString(INPUT_SOURCE_LABEL).orEmpty(),
            postCount = OFFLINE_SAVE_POST_COUNT,
            everyNight = false,
        )
        return target to source
    }
    val target = OfflineReadTarget(
        mainFeed = enumOrNull<RedditMainFeed>(input.getString(INPUT_FEED)) ?: return null,
        sort = enumOrNull<RedditFeedSort>(input.getString(INPUT_SORT)) ?: RedditFeedSort.BEST,
        timePeriod = enumOrNull<RedditListingTimePeriod>(input.getString(INPUT_TIME_PERIOD))
            ?: RedditListingTimePeriod.ALL,
    )
    return target to OfflineSource(
        kind = OfflineSourceKind.MAIN_FEED,
        id = requireNotNull(target.mainFeed).name,
        postCount = OFFLINE_SAVE_POST_COUNT,
        everyNight = false,
    )
}

/**
 * ISSUE265_SAVE_FOR_OFFLINE_V1: the feed shown, saved by hand now, with a notification.
 * OFFLINENIGHT05_ONE_STORAGE_FOR_BOTH_SAVES_V1: into the same copy the nightly save uses (it wrote
 * the reader's own stored feed, whose comments the next 200 opened threads pushed out). A feed
 * saved only by hand is listed as that and runs out by the same "Keep for".
 */
internal class OfflineSaveWorker(
    appContext: Context,
    workerParameters: WorkerParameters,
) : CoroutineWorker(appContext, workerParameters) {
    override suspend fun doWork(): Result {
        val account = inputData.getString(INPUT_ACCOUNT)?.trim()?.takeIf(String::isNotEmpty)
            ?: return Result.success()
        val (target, source) = offlineSaveTargetOf(inputData) ?: return Result.success()
        val notifications = OfflineSaveNotifications(applicationContext)
        val runtime = runCatching { AuthApplicationRuntimeFactory.create(applicationContext) }.getOrNull()
        val reader = runtime?.offlineSourceReader
        if (
            runtime == null || reader == null ||
            inboxWorkerAccountSignedIn(runtime.accountSessionDirectory, account) != true
        ) {
            notifications.finished(null)
            return Result.success()
        }
        val copies = OfflineCopies.of(applicationContext)
        RemoteImageLoader.offlineImageStore = copies.images
        val store = OfflineChoicesStore(applicationContext)
        val keep = store.readOrNull(account)?.keep ?: OfflineKeep.WEEK
        var listed = false
        val run = notifications.clearedIfStopped {
            saveOfflineSource(
                accountStableId = account,
                sourceKey = source.key,
                target = target,
                postCount = OFFLINE_SAVE_POST_COUNT,
                keep = keep,
                resume = null,
                reader = reader,
                copies = copies,
                commentLoader = runtime.redditCommentLoader,
                includeNsfw = inputData.getBoolean(INPUT_INCLUDE_NSFW, false),
                saveImage = { uri -> RemoteImageLoader.saveForOffline(uri, copies.images) },
                // Taken off the list while it runs: not put back by the next post.
                wanted = {
                    offlineAccountSignedIn(runtime.accountSessionDirectory, account) &&
                        (!listed || store.readOrNull(account)?.source(source.key) != null)
                },
                checkpoint = { pending ->
                    val _ = store.update(account) { choices ->
                        (if (listed) choices else choices.withSource(source)).changing(source.key) { it.saved(pending, finished = false) }
                    }
                    listed = true
                },
                active = { offlineAccountActive(runtime.accountSessionDirectory, account) },
                progress = notifications::progress,
            )
        }
        if (run.posts > 0) {
            val _ = store.update(account) { choices -> choices.changing(source.key) { it.saved(run) } }
            OfflineNight.sync(applicationContext, account)
        }
        notifications.finished(
            if (run.problem == OfflineProblem.SIGN_IN && run.posts == 0) {
                null
            } else {
                OfflineSaveRun(run.posts, run.threads, run.images, feedFailed = run.posts == 0)
            },
        )
        return Result.success()
    }
}

/** [source] added when the list does not have it. */
internal fun OfflineChoices.withSource(source: OfflineSource): OfflineChoices =
    if (source(source.key) == null) copy(sources = sources + source) else this

/** A progress notification while saving and one line when done; silent without permission. */
internal class OfflineSaveNotifications(context: Context) {
    private val appContext = context.applicationContext

    // OFFLINEAUDIT01_OFFLINE_SAVE_TEXTS_ARE_RESOURCES_V1 (code review 2026-11-26): the texts and
    // the channel were English literals in every language.
    fun progress(done: Int, total: Int) {
        post(
            NotificationCompat.Builder(appContext, OFFLINE_SAVE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_subshell)
                .setContentTitle(appContext.getString(R.string.offline_saving_title))
                .setContentText(appContext.resources.getQuantityString(R.plurals.offline_progress, total, done, total))
                .setProgress(total, done, total == 0)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true),
        )
    }

    fun finished(run: OfflineSaveRun?) {
        val text = when {
            run == null -> appContext.getString(R.string.offline_sign_in_to_save)
            run.feedFailed -> appContext.getString(R.string.offline_feed_failed)
            else -> appContext.resources.getQuantityString(
                R.plurals.offline_ready_posts,
                run.posts,
                run.posts,
                appContext.resources.getQuantityString(R.plurals.offline_ready_threads, run.threads, run.threads),
                appContext.resources.getQuantityString(R.plurals.offline_ready_images, run.images, run.images),
            )
        }
        post(
            NotificationCompat.Builder(appContext, OFFLINE_SAVE_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_subshell)
                .setContentTitle(
                    appContext.getString(
                        if (run != null && !run.feedFailed) R.string.offline_saved_title else R.string.offline_not_saved_title,
                    ),
                )
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true),
        )
    }

    /**
     * OFFLINEAUDIT01_A_STOPPED_SAVE_LEAVES_NO_PROGRESS_BEHIND_V1 (code review 2026-11-26): the
     * progress notification is ongoing, and only [finished] replaced it; a save Android stopped
     * (the network went, the ten-minute limit, a second tap replacing it) or one that threw left
     * "Saving for offline · 12 of 50 posts" in the shade for good.
     */
    suspend fun <T> clearedIfStopped(save: suspend () -> T): T =
        try {
            save()
        } catch (stopped: CancellationException) {
            cancel()
            throw stopped
        } catch (failure: Exception) {
            post(
                NotificationCompat.Builder(appContext, OFFLINE_SAVE_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification_subshell)
                    .setContentTitle(appContext.getString(R.string.offline_not_saved_title))
                    .setContentText(appContext.getString(R.string.offline_save_stopped))
                    .setAutoCancel(true),
            )
            throw failure
        }

    fun cancel() {
        NotificationManagerCompat.from(appContext).cancel(OFFLINE_SAVE_NOTIFICATION_ID)
    }

    @SuppressLint("MissingPermission") // canPost checks it.
    private fun post(builder: NotificationCompat.Builder) {
        if (!canPost()) return
        ensureChannel()
        NotificationManagerCompat.from(appContext).notify(OFFLINE_SAVE_NOTIFICATION_ID, builder.build())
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
            NotificationChannel(
                OFFLINE_SAVE_CHANNEL_ID,
                appContext.getString(R.string.offline_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = appContext.getString(R.string.offline_channel_description)
            },
        )
    }
}

private inline fun <reified T : Enum<T>> enumOrNull(name: String?): T? =
    enumValues<T>().firstOrNull { it.name == name }

private const val INPUT_ACCOUNT = "account"
private const val INPUT_FEED = "feed"
private const val INPUT_SOURCE_KIND = "source_kind"
private const val INPUT_SOURCE_ID = "source_id"
private const val INPUT_SOURCE_LABEL = "source_label"
private const val INPUT_SORT = "sort"
private const val INPUT_TIME_PERIOD = "time_period"
private const val INPUT_INCLUDE_NSFW = "include_nsfw"
private const val OFFLINE_SAVE_TAG = "subshell-offline-save"
private const val OFFLINE_SAVE_UNIQUE_WORK = "subshell-offline-save"
internal const val OFFLINE_SAVE_CHANNEL_ID = "subshell_offline"
private const val OFFLINE_SAVE_NOTIFICATION_ID = 26_501
