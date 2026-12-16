package io.github.brealorg.subshell.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.BatteryManager
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.BackoffPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.brealorg.subshell.auth.AuthApplicationRuntimeFactory
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.account.AccountSessionDirectory
import io.github.brealorg.subshell.data.account.AccountSessionDirectorySnapshot
import io.github.brealorg.subshell.data.account.AccountSessionSource
import io.github.brealorg.subshell.data.diagnostics.DiagnosticEventStore
import io.github.brealorg.subshell.data.privateprefs.SealedKeysPreferences
import io.github.brealorg.subshell.media.RemoteImageLoader
import io.github.brealorg.subshell.ui.DefaultSubshellSettings
import io.github.brealorg.subshell.ui.SubshellSettings
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * OFFLINENIGHT03_ONCE_A_DAY_ON_WIFI_AND_THE_CHARGER_V1: a daily job says which sources are due and
 * what the phone lacks for them just then; the saves themselves wait for a network that is not
 * metered and the charger, one job per source, one after the other. A night without either is
 * saved as soon as both are there.
 */
internal object OfflineNight {
    /** Schedules the daily job while there is something to save or to let run out, else stops it. */
    fun sync(context: Context, accountStableId: String) {
        val choices = OfflineChoicesStore(context).readOrNull(accountStableId) ?: return
        val work = WorkManager.getInstance(context.applicationContext)
        // Another account's job is the same job: it goes through every account's copies, and stops
        // itself when there is nothing left to do.
        if (choices.due.isEmpty() && choices.sources.isEmpty()) return
        val request = PeriodicWorkRequestBuilder<OfflineNightWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(untilNightMillis(ZonedDateTime.now()), TimeUnit.MILLISECONDS)
            .build()
        work.enqueueUniquePeriodicWork(OFFLINE_NIGHT_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** "Save now": at once, on the network there is, charging or not. */
    fun saveNow(context: Context, accountStableId: String) {
        val _ = OfflineChoicesStore(context).update(accountStableId) { it.copy(waitingFor = emptySet()) }
        enqueueSources(context, accountStableId, atOnce = true)
    }

    fun cancelSources(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(OFFLINE_SOURCES_WORK)
    }

    /**
     * Takes the place of the saves still waiting from the night before: they know only the sources
     * chosen then. One that is under way goes on from where it was.
     */
    fun enqueueSources(context: Context, accountStableId: String, atOnce: Boolean) {
        val sources = OfflineChoicesStore(context).readOrNull(accountStableId)?.let { if (atOnce) it.nightly else it.due }.orEmpty()
        val requests: List<OneTimeWorkRequest> = sources.map { source ->
            OneTimeWorkRequestBuilder<OfflineSourceWorker>()
                .setConstraints(offlineSaveConstraints(atOnce))
                // REFINE01_A_REFUSED_SAVE_TRIES_AGAIN_AFTER_THE_RATE_WINDOW_V1: WorkManager's 30 s default
                // retried inside Reddit's 600 s rate window three times and gave up until the next night.
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, OFFLINE_SAVE_BACKOFF_MINUTES, TimeUnit.MINUTES)
                .setInputData(
                    Data.Builder()
                        .putString(INPUT_ACCOUNT, accountStableId)
                        .putString(INPUT_SOURCE, source.key)
                        .build(),
                )
                .build()
        }
        if (requests.isEmpty()) return
        val work = WorkManager.getInstance(context.applicationContext)
        requests.drop(1)
            .fold(work.beginUniqueWork(OFFLINE_SOURCES_WORK, ExistingWorkPolicy.REPLACE, requests.first())) { chain, next -> chain.then(next) }
            .enqueue()
    }

    /** OFFLINENIGHT02_LOGOUT_TAKES_THE_COPIES_V1: before the cache goes, which names the pictures. */
    suspend fun forgetAccount(context: Context, accountStableId: String) = withContext(Dispatchers.IO) {
        bestEffort { OfflineChoicesStore(context).forgetAccount(accountStableId) }
        bestEffort { cancelSources(context) }
        bestEffort { OfflineCopies.of(context).removeAll(accountStableId) }
        OfflineCopiesShown.clear()
    }
}

/** The daily job starts at two at night; Android may move it, and the saves wait for their conditions. */
internal fun untilNightMillis(now: ZonedDateTime): Long {
    val tonight = now.with(LocalTime.of(2, 0))
    val next = if (tonight.isAfter(now)) tonight else now.plusDays(1).with(LocalTime.of(2, 0))
    return Duration.between(now, next).toMillis()
}

/** As the Inbox check asks for its network: a VPN counts (WorkManager's own types leave one out). */
internal fun offlineSaveConstraints(atOnce: Boolean): Constraints = Constraints.Builder().apply {
    val type = if (atOnce) NetworkType.CONNECTED else NetworkType.UNMETERED
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        setRequiredNetworkRequest(
            NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .apply { if (!atOnce) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
                .build(),
            type,
        )
    } else {
        setRequiredNetworkType(type)
    }
    setRequiresCharging(!atOnce)
}.build()

/** What the phone lacks for a save at night, right now. */
internal fun offlineWaits(context: Context): Set<OfflineWait> = buildSet {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val unmetered = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    if (!unmetered) add(OfflineWait.WIFI)
    if (context.getSystemService(BatteryManager::class.java)?.isCharging != true) add(OfflineWait.CHARGING)
}

/** Runs once a day whatever the phone's state: lets old posts run out and starts what is due. */
internal class OfflineNightWorker(
    appContext: Context,
    workerParameters: WorkerParameters,
) : CoroutineWorker(appContext, workerParameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val runtime = runCatching { AuthApplicationRuntimeFactory.create(applicationContext) }.getOrNull()
            ?: return@withContext Result.success()
        val directory = hydratedOrNull(runtime.accountSessionDirectory) ?: return@withContext Result.success()
        val store = OfflineChoicesStore(applicationContext)
        val copies = OfflineCopies.of(applicationContext)
        val accounts = directory.accounts.filter { it.source == AccountSessionSource.AUTHENTICATED }.map { it.stableId }
        accounts.forEach { account ->
            val choices = store.readOrNull(account) ?: return@forEach
            if (choices.sources.isNotEmpty()) bestEffort { expireOfflineSources(account, choices, copies, store, System.currentTimeMillis()) }
        }
        // Reddit is read with the active account's own sign-in; another account's sources wait
        // until it is the active one.
        val active = directory.activeAccountId.takeIf { it in accounts }
        val due = active?.let { store.readOrNull(it) }?.due.orEmpty()
        if (active != null && due.isNotEmpty()) {
            val _ = store.update(active) { it.copy(waitingFor = offlineWaits(applicationContext)) }
            OfflineNight.enqueueSources(applicationContext, active, atOnce = false)
        }
        if (accounts.all { store.readOrNull(it)?.sources?.isEmpty() == true }) {
            WorkManager.getInstance(applicationContext).cancelUniqueWork(OFFLINE_NIGHT_WORK)
        }
        Result.success()
    }
}

/**
 * OFFLINENIGHT02_A_SAVED_POST_RUNS_OUT_V1: posts past "Keep for" go, and a feed only saved by hand
 * leaves the list with its last post. A source saved every night has a day's grace, so one night
 * that failed never takes away what is there; the save itself takes out what has run out.
 */
internal fun expireOfflineSources(
    accountStableId: String,
    choices: OfflineChoices,
    copies: OfflineCopies,
    store: OfflineChoicesStore,
    nowEpochMillis: Long,
) {
    val grace = if (choices.due.isEmpty()) 0L else 24L * 60L * 60L * 1_000L
    copies.expire(accountStableId, choices.keep.keepSince(nowEpochMillis) - grace)
    val _ = store.update(accountStableId) { current ->
        current.copy(
            sources = current.sources.mapNotNull { source ->
                if (source.savedAtEpochMillis == null || copies.copy(accountStableId, source.key) != null) {
                    source
                } else {
                    source.takeIf(OfflineSource::everyNight)?.copy(savedAtEpochMillis = null, savedPosts = 0, savedThreads = 0, savedImages = 0)
                }
            },
        )
    }
}

/** Saves one source; see [saveOfflineSource] for what it does and what a stopped one keeps. */
internal class OfflineSourceWorker(
    appContext: Context,
    workerParameters: WorkerParameters,
) : CoroutineWorker(appContext, workerParameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val account = inputData.getString(INPUT_ACCOUNT)?.takeIf(String::isNotBlank) ?: return@withContext Result.success()
        val key = inputData.getString(INPUT_SOURCE) ?: return@withContext Result.success()
        val store = OfflineChoicesStore(applicationContext)
        val choices = store.readOrNull(account) ?: return@withContext Result.success()
        val source = choices.source(key) ?: return@withContext Result.success()
        val target = source.readTarget() ?: return@withContext Result.success()
        val runtime = runCatching { AuthApplicationRuntimeFactory.create(applicationContext) }.getOrNull()
        val reader = runtime?.offlineSourceReader ?: return@withContext Result.success()
        // Also reads the account directory, which the reader needs (it checks the active account).
        val _ = hydratedOrNull(runtime.accountSessionDirectory)
        val _ = store.update(account) { it.copy(waitingFor = emptySet()) }
        val copies = OfflineCopies.of(applicationContext)
        RemoteImageLoader.offlineImageStore = copies.images
        val diagnostics = DiagnosticEventStore(applicationContext)
        val run = saveOfflineSource(
            accountStableId = account,
            sourceKey = key,
            target = target,
            postCount = source.postCount,
            keep = choices.keep,
            resume = source.pending,
            reader = reader,
            copies = copies,
            commentLoader = runtime.redditCommentLoader,
            includeNsfw = nsfwPostsShown(applicationContext),
            saveImage = { uri -> RemoteImageLoader.saveForOffline(uri, copies.images) },
            wanted = {
                store.readOrNull(account)?.source(key) != null &&
                    offlineAccountSignedIn(runtime.accountSessionDirectory, account)
            },
            checkpoint = { pending -> val _ = store.update(account) { it.changing(key) { source -> source.saved(pending, finished = false) } } },
            active = { offlineAccountActive(runtime.accountSessionDirectory, account) },
            recordFailure = { details ->
                bestEffort { diagnostics.recordBackgroundFailure(scopeKey = OFFLINE_SAVE_SCOPE, details = details) }
            },
        )
        val _ = store.update(account) { it.changing(key) { source -> source.saved(run) } }
        if (run.retryable && runAttemptCount < OFFLINE_SAVE_RETRIES) Result.retry() else Result.success()
    }
}

/** What a save has so far; the posts are there from the first one. */
internal fun OfflineSource.saved(pending: OfflinePending, finished: Boolean): OfflineSource = copy(
    savedAtEpochMillis = pending.startedAtEpochMillis,
    savedPosts = pending.total,
    savedThreads = pending.threads,
    savedImages = pending.images,
    problem = null,
    pending = pending.takeUnless { finished },
)

/** A save that came to nothing leaves what was there and says why; a whole one is finished. */
internal fun OfflineSource.saved(run: OfflineSourceRun): OfflineSource = when {
    run.problem != null -> copy(problem = run.problem)
    run.posts == 0 -> this
    else -> copy(savedPosts = run.posts, savedThreads = run.threads, savedImages = run.images, problem = null, pending = null)
}

internal fun offlineAccountSignedIn(directory: AccountSessionDirectory?, accountStableId: String): Boolean =
    directory?.snapshot()?.accounts.orEmpty().any {
        it.stableId == accountStableId && it.source == AccountSessionSource.AUTHENTICATED
    }

/** OFFLINEREVIEW01_ANOTHER_ACTIVE_ACCOUNT_IS_A_WAIT_NOT_A_SIGN_IN_V1: the account Reddit is read for. */
internal fun offlineAccountActive(directory: AccountSessionDirectory?, accountStableId: String): Boolean =
    directory?.snapshot()?.let { it.activeAccountId == accountStableId } == true

private suspend fun hydratedOrNull(directory: AccountSessionDirectory?): AccountSessionDirectorySnapshot? = try {
    directory?.hydratedSnapshot()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

private fun nsfwPostsShown(context: Context): Boolean =
    runCatching {
        context.getSharedPreferences(SealedKeysPreferences.SETTINGS_PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getBoolean(SubshellSettings.SHOW_NSFW_POSTS, DefaultSubshellSettings.showNsfwPosts)
    }.getOrDefault(false)

// The scope names the subsystem only (DIAG04 action token).
private const val OFFLINE_SAVE_SCOPE = "offline_background_save"
private const val OFFLINE_SAVE_RETRIES = 3

/** Longer than Reddit's 600 s rate window: 10, 20 and 40 minutes. */
internal const val OFFLINE_SAVE_BACKOFF_MINUTES = 10L
private const val INPUT_ACCOUNT = "account"
private const val INPUT_SOURCE = "source"
internal const val OFFLINE_NIGHT_WORK = "subshell-offline-night"
internal const val OFFLINE_SOURCES_WORK = "subshell-offline-sources"
