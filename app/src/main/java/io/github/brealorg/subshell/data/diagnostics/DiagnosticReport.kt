package io.github.brealorg.subshell.data.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import io.github.brealorg.subshell.BuildConfig
import io.github.brealorg.subshell.bestEffort
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

internal data class DiagnosticReportEnvironment(
    val appVersionName: String,
    val appVersionCode: Long,
    val buildType: String,
    val debugSlot: String,
    val androidApi: Int,
    val androidRelease: String,
    val deviceManufacturer: String,
    val deviceModel: String,
    val screenWidthDp: Int,
    val screenHeightDp: Int,
    val smallestScreenWidthDp: Int,
    // ISSUE240_DIAGNOSTICS_FLAG_CHANGED_API_VALUES_V1: default/custom/unknown
    // only, never the values.
    val redditApiValues: String = "default",
    // DIAGNOISE01_A_PREVIEW_ANDROID_SAYS_SO_V1: a preview (Android 18 Beta 1 reports
    // release 17, API 37) is named by its codename; "REL" on a released Android.
    val androidCodename: String = "REL",
    // DIAGDETAIL01_THE_ANDROID_BUILD_IS_NAMED_V1: Android's public build ID and security patch
    // level, so a report from a beta says which beta.
    val androidBuildId: String = "",
    val androidSecurityPatch: String = "",
)

internal data class StagedDiagnosticReport(
    val file: File,
    val text: String,
)

internal data class DiagnosticGitHubRepository(
    val owner: String,
    val name: String,
) {
    init {
        require(owner.matches(GITHUB_OWNER_PATTERN))
        require(name.matches(GITHUB_REPOSITORY_PATTERN))
    }
}

internal data class DiagnosticSupportConfiguration(
    val emailAddress: String? = null,
    val githubRepository: DiagnosticGitHubRepository? = null,
) {
    init {
        require(emailAddress == null || emailAddress.matches(SUPPORT_EMAIL_PATTERN))
    }

    val hasCanonicalDestinations: Boolean
        get() = emailAddress != null || githubRepository != null
}

/** Canonical public support destination for user-initiated diagnostic reports. */
internal object SubshellDiagnosticSupport {
    val configuration = DiagnosticSupportConfiguration(
        githubRepository = DiagnosticGitHubRepository(
            owner = "brealorg",
            name = "subshell",
        ),
    )
}

internal fun diagnosticReportEnvironment(context: Context): DiagnosticReportEnvironment {
    val configuration = context.resources.configuration
    return DiagnosticReportEnvironment(
        appVersionName = safeEnvironmentText(BuildConfig.VERSION_NAME),
        appVersionCode = BuildConfig.VERSION_CODE.toLong(),
        buildType = safeEnvironmentText(BuildConfig.BUILD_TYPE),
        debugSlot = safeEnvironmentText(BuildConfig.DEBUG_SLOT),
        androidApi = Build.VERSION.SDK_INT,
        androidRelease = safeEnvironmentText(Build.VERSION.RELEASE.orEmpty()),
        androidCodename = safeEnvironmentText(Build.VERSION.CODENAME.orEmpty()).ifBlank { "REL" },
        androidBuildId = safeEnvironmentText(Build.ID.orEmpty()),
        androidSecurityPatch = safeEnvironmentText(Build.VERSION.SECURITY_PATCH.orEmpty()),
        deviceManufacturer = safeEnvironmentText(Build.MANUFACTURER.orEmpty()),
        deviceModel = safeEnvironmentText(Build.MODEL.orEmpty()),
        screenWidthDp = configuration.screenWidthDp.coerceAtLeast(0),
        screenHeightDp = configuration.screenHeightDp.coerceAtLeast(0),
        smallestScreenWidthDp = configuration.smallestScreenWidthDp.coerceAtLeast(0),
    )
}

internal fun buildDiagnosticReport(
    snapshot: DiagnosticSnapshot,
    environment: DiagnosticReportEnvironment,
    generatedAtEpochMs: Long = System.currentTimeMillis(),
    crashes: List<CrashRecord> = emptyList(),
    // ISSUE272: null leaves the [notifications] section out (older callers).
    notifications: NotificationDiagnostics? = null,
    inboxStatus: Map<String, InboxCheckSummary>? = null,
    // ISSUE32: null leaves the [reddit_refusals] section out (older callers).
    oauthClientMode: String? = null,
    redditRefusals: List<RedditRefusal>? = null,
    // ISSUE281: null leaves the [reddit_reads] section out (older callers).
    redditReads: List<RedditReadEvent>? = null,
    rateLimit: RedditRateLimitSnapshot? = null,
    // REDDITCHECK01: null (never checked) leaves the [reddit_access_check] section out.
    redditAccessCheck: RedditAccessCheckRecord? = null,
    // DIAGDETAIL01_MEDIA_COUNTS_GIVE_THE_FAILURE_RATE_V1: null leaves [media_counts] out.
    mediaCounts: List<MediaOutcomeDay>? = null,
    // DIAGDETAIL01_THE_REPORT_SAYS_A_DETAILED_LOG_EXISTS_V1: the mode and how many entries; the
    // entries themselves are never part of this report.
    detailedLog: DetailedLogStatus? = null,
): String = buildString {
    appendLine("subshell diagnostic report")
    appendLine("schema=DIAG01A1_V1")
    appendLine("generated_utc=${formatUtcTimestamp(generatedAtEpochMs)}")
    appendLine()
    appendLine("[environment]")
    appendLine("app_version=${environment.appVersionName}")
    appendLine("app_version_code=${environment.appVersionCode}")
    appendLine("build_type=${environment.buildType}")
    appendLine("debug_slot=${environment.debugSlot.ifBlank { "none" }}")
    appendLine("android_api=${environment.androidApi}")
    appendLine("android_release=${environment.androidRelease}")
    if (environment.androidCodename != "REL") appendLine("android_preview=${environment.androidCodename}")
    if (environment.androidBuildId.isNotBlank()) appendLine("android_build=${environment.androidBuildId}")
    if (environment.androidSecurityPatch.isNotBlank()) appendLine("security_patch=${environment.androidSecurityPatch}")
    appendLine("device=${environment.deviceManufacturer} ${environment.deviceModel}".trim())
    appendLine("screen_width_dp=${environment.screenWidthDp}")
    appendLine("screen_height_dp=${environment.screenHeightDp}")
    appendLine("smallest_screen_width_dp=${environment.smallestScreenWidthDp}")
    appendLine("reddit_api_values=${environment.redditApiValues}")
    appendLine()
    appendLine("[buffer]")
    appendLine("events=${snapshot.events.size}")
    appendLine("dropped_events=${snapshot.droppedEventCount}")
    appendLine("invalid_records=${snapshot.invalidRecordCount}")
    appendLine("bytes_used=${snapshot.bytesUsed}")
    appendLine("max_events=${snapshot.maxEvents}")
    appendLine("max_bytes=${snapshot.maxBytes}")
    appendLine()
    appendLine("[privacy]")
    appendLine("raw_content=not_collected")
    appendLine("usernames=not_collected")
    appendLine("oauth_tokens=not_collected")
    appendLine("cookies=not_collected")
    appendLine("request_response_bodies=not_collected")
    // CRASH01_CRASHES_ARE_RECORDED_LOCALLY_V1
    appendLine("exception_messages=not_collected")
    appendLine("crash_details=exception_classes_and_code_locations_only")
    detailedLog?.let { status ->
        appendLine("detailed_log=${status.mode.token}")
        appendLine("detailed_log_entries=${status.entries} (never in this report; shared separately)")
    }
    appendNotificationDiagnostics(notifications, inboxStatus)
    appendRedditRefusals(oauthClientMode, redditRefusals)
    appendRedditReads(redditReads, rateLimit)
    appendRedditAccessCheck(redditAccessCheck)
    appendMediaCounts(mediaCounts, generatedAtEpochMs)
    appendLine()
    appendLine("[crashes]")
    crashes.forEach { crash ->
        append(formatUtcTimestamp(crash.timestampEpochMs))
        append(" kind=${crash.kind.token}")
        append(" app_version_code=${crash.appVersionCode ?: "unknown"}")
        if (crash.exceptionClasses.isNotEmpty()) {
            append(" exception=${crash.exceptionClasses.joinToString("<-")}")
        }
        crash.topFrame?.let { append(" top=$it") }
        if (crash.appFrames.isNotEmpty()) {
            append(" app_frames=${crash.appFrames.joinToString(",")}")
        }
        appendLine()
    }
    appendLine()
    appendLine("[events]")
    // DIAGAUDIT01_A_REPORT_HOLDS_TWO_WEEKS_V1: only the last 14 days go into a
    // report (a public issue would otherwise show months of when the app was used).
    // DIAGAUDIT01_A_REPORT_FITS_A_GITHUB_ISSUE_V1: the newest events that keep the
    // whole report within MAX_DIAGNOSTIC_REPORT_CHARS (GitHub refuses a longer body).
    val windowStart = generatedAtEpochMs - DIAGNOSTIC_REPORT_EVENT_WINDOW_MS
    val recent = snapshot.events.filter { event -> event.timestampEpochMs >= windowStart }
    val lines = recent.map(::diagnosticEventLine)
    val room = MAX_DIAGNOSTIC_REPORT_CHARS - length - EVENT_SECTION_HEADER_ROOM
    var used = 0
    var kept = 0
    for (line in lines.asReversed()) {
        if (used + line.length + 1 > room) break
        used += line.length + 1
        kept++
    }
    appendLine("window_days=$DIAGNOSTIC_REPORT_EVENT_WINDOW_DAYS")
    appendLine("older_events_left_out=${snapshot.events.size - recent.size}")
    appendLine("events_left_out_for_length=${lines.size - kept}")
    lines.takeLast(kept).forEach(::appendLine)
}

private fun diagnosticEventLine(event: DiagnosticEvent): String = buildString {
    append(formatUtcTimestamp(event.timestampEpochMs))
    // DIAGDETAIL01_EACH_EVENT_SAYS_ITS_VERSION_V1
    event.appVersionCode?.let { append(" version=$it") }
    append(" level=${event.level.name.lowercase(Locale.ROOT)}")
    append(" subsystem=${event.subsystem.name.lowercase(Locale.ROOT)}")
    append(" operation=${event.operation.name.lowercase(Locale.ROOT)}")
    append(" outcome=${event.outcome.name.lowercase(Locale.ROOT)}")
    event.scopeFingerprint?.let { append(" scope=$it") }
    // DIAG04_EVENT_FIELDS_APPENDED_V1
    event.action?.let { append(" action=$it") }
    event.appVersionFrom?.let { append(" from_version_code=$it") }
    event.appVersionTo?.let { append(" to_version_code=$it") }
    event.frames?.let { append(" frames=$it") }
    event.jankFrames?.let { append(" jank_frames=$it") }
    event.worstFrameMs?.let { append(" worst_frame_ms=$it") }
    event.worstFrameScreen?.let { append(" worst_frame_screen=$it") }
    event.worstFrameAtStart?.let { append(" worst_frame_at_start=$it") }
    event.popularCommunities?.let { append(" popular_communities=$it") }
    event.searchedCommunities?.let { append(" searched_communities=$it") }
    event.accountOver18?.let { append(" account_over_18=$it") }
    event.accountSearchOver18?.let { append(" account_search_include_over_18=$it") }
    event.failure?.let { failure ->
        failure.httpStatusCode?.let { append(" http=$it") }
        failure.retryable?.let { append(" retryable=$it") }
        failure.retryAfterMs?.let { append(" retry_after_ms=$it") }
        failure.transportKind?.let { append(" transport=$it") }
        failure.protocolKind?.let { append(" protocol=$it") }
        failure.jsonPath?.let { append(" json_path=$it") }
        failure.localKind?.let { append(" local=$it") }
        failure.exceptionClass?.let { append(" exception=$it") }
        failure.codeLocation?.let { append(" at=$it") }
        failure.mediaErrorType?.let { append(" media_error_type=$it") }
        failure.mediaDecoder?.let { append(" decoder=$it") }
        failure.mediaMime?.let { append(" mime=$it") }
        failure.mediaHost?.let { append(" media_host=$it") }
        failure.providerCode?.let { append(" provider_code=${reportToken(it)}") }
        failure.mediaCode?.let { append(" media_code=${reportToken(it)}") }
        failure.networkValidated?.let { append(" network_validated=$it") }
        failure.networkMetered?.let { append(" network_metered=$it") }
        failure.deviceIdle?.let { append(" device_idle=$it") }
    }
}

internal fun stageDiagnosticReport(
    context: Context,
    reportText: String,
    generatedAtEpochMs: Long = System.currentTimeMillis(),
    // DIAGDETAIL02: the detailed log is staged the same way under its own name.
    namePrefix: String = "subshell-diagnostic",
): StagedDiagnosticReport = synchronized(DiagnosticReportStaging) {
    val directory = File(context.applicationContext.cacheDir, DIAGNOSTIC_REPORT_DIRECTORY)
    if (!directory.exists() && !directory.mkdirs()) {
        throw IllegalStateException("Unable to create diagnostic report directory")
    }
    // DIAGAUDIT01_A_SHARED_REPORT_STAYS_FOR_AN_HOUR_V1: a file handed to a share or
    // mail app a moment ago may not be read yet; only older ones are removed.
    directory.listFiles()?.forEach { existing ->
        if (existing.isDirectory) {
            val wasEmpty = existing.list().isNullOrEmpty()
            existing.listFiles()?.forEach { report ->
                if (report.isFile && generatedAtEpochMs - report.lastModified() > STAGED_DIAGNOSTIC_REPORT_KEEP_MS) {
                    bestEffort { report.delete() }
                }
            }
            // SECLEAD02REVIEW01_A_FRESH_FOLDER_IS_NOT_SWEPT_V1: a folder emptied of old reports goes;
            // one that was empty already goes only once it is old too (a staging in another
            // process may have just made it).
            val oldFolder = generatedAtEpochMs - existing.lastModified() > STAGED_DIAGNOSTIC_REPORT_KEEP_MS
            if (existing.list().isNullOrEmpty() && (!wasEmpty || oldFolder)) {
                bestEffort { existing.delete() }
            }
        } else if (existing.isFile && generatedAtEpochMs - existing.lastModified() > STAGED_DIAGNOSTIC_REPORT_KEEP_MS) {
            bestEffort { existing.delete() }
        }
    }
    // SECLEAD02_A_STAGED_REPORT_CANNOT_BE_GUESSED_V1 (security audit run 1, lead 2): the widget
    // host can make Subshell grant it a content URI it names (Glance's lazy-list template is a
    // mutable PendingIntent under Subshell's identity), and a report's name was its second, so an
    // hour of reports was a few thousand guesses away. Each report sits in a folder of its own
    // with a random name; the file keeps its readable name for the share sheet.
    val folder = File(directory, UUID.randomUUID().toString())
    if (!folder.mkdirs()) throw IllegalStateException("Unable to create diagnostic report directory")
    val file = File(
        folder,
        "$namePrefix-${formatFileTimestamp(generatedAtEpochMs)}.txt",
    )
    FileOutputStream(file).use { output ->
        output.write(reportText.toByteArray(Charsets.UTF_8))
        output.fd.sync()
    }
    StagedDiagnosticReport(file = file, text = reportText)
}

/** One staging at a time in this process (SECLEAD02REVIEW01). */
private object DiagnosticReportStaging

/** DIAGAUDIT01_CLEAR_REMOVES_THE_STAGED_REPORTS_V1: Clear leaves no report copy behind. */
internal fun clearStagedDiagnosticReports(context: Context) {
    File(context.applicationContext.cacheDir, DIAGNOSTIC_REPORT_DIRECTORY).listFiles()?.forEach { existing ->
        bestEffort { existing.deleteRecursively() }
    }
}

internal fun diagnosticReportClipboardText(report: StagedDiagnosticReport): String =
    report.text

internal fun copyDiagnosticReport(
    context: Context,
    report: StagedDiagnosticReport,
): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    return runCatching {
        clipboard.setPrimaryClip(
            ClipData.newPlainText(
                "subshell diagnostic report",
                diagnosticReportClipboardText(report),
            ),
        )
        true
    }.getOrDefault(false)
}

internal fun shareDiagnosticReport(
    context: Context,
    report: StagedDiagnosticReport,
    subject: String = "subshell diagnostic report",
): Boolean {
    val uri = diagnosticReportUri(context, report) ?: return false
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(context.contentResolver, subject, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return runCatching {
        context.startActivity(Intent.createChooser(send, subject))
        true
    }.getOrDefault(false)
}

internal fun shareDiagnosticReportByEmail(
    context: Context,
    report: StagedDiagnosticReport,
    emailAddress: String,
    environment: DiagnosticReportEnvironment,
): Boolean {
    val normalizedEmail = emailAddress.trim().takeIf { it.matches(SUPPORT_EMAIL_PATTERN) }
        ?: return false
    val uri = diagnosticReportUri(context, report) ?: return false
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_EMAIL, arrayOf(normalizedEmail))
        putExtra(
            Intent.EXTRA_SUBJECT,
            "subshell diagnostic report · ${environment.appVersionName}",
        )
        putExtra(
            Intent.EXTRA_TEXT,
            "Please describe what happened. A sanitized subshell diagnostic report is attached.",
        )
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(context.contentResolver, "subshell diagnostic report", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return runCatching {
        context.startActivity(Intent.createChooser(send, "Send diagnostic report by email"))
        true
    }.getOrDefault(false)
}

internal fun buildPrefilledDiagnosticGitHubIssueUrl(
    repository: DiagnosticGitHubRepository,
    environment: DiagnosticReportEnvironment,
): String {
    val issueEndpoint = java.net.URI(
        "https",
        "github.com",
        "/${repository.owner}/${repository.name}/issues/new",
        null,
    ).toASCIIString()
    val additionalContext =
        "Screen: ${environment.screenWidthDp} × ${environment.screenHeightDp} dp " +
            "(smallest ${environment.smallestScreenWidthDp} dp)"
    val fields = listOf(
        "template" to GITHUB_BUG_REPORT_TEMPLATE,
        "version" to "${environment.appVersionName} (${environment.appVersionCode})",
        "android" to "Android ${environment.androidRelease}" +
            (if (environment.androidCodename != "REL") " preview ${environment.androidCodename}" else "") +
            " (API ${environment.androidApi})",
        "device" to "${environment.deviceManufacturer} ${environment.deviceModel}".trim(),
        // DIAGISSUE01_THE_REPORT_GOES_WITH_THE_ISSUE_V1: the report itself stays
        // out of the link (browser history, GitHub's link length); the button
        // copies it, and the form's empty Diagnostic report field asks for it,
        // so a long-press Paste puts in the report alone.
        "additional" to additionalContext,
    )
    return issueEndpoint + "?" + fields.joinToString("&") { (key, value) ->
        "${urlEncode(key)}=${urlEncode(value)}"
    }
}

internal enum class PrefilledDiagnosticIssueOutcome {
    /** The form opened and the report is on the clipboard, ready to paste. */
    OPENED_REPORT_COPIED,

    /** The form opened, but the clipboard refused the report. */
    OPENED_REPORT_NOT_COPIED,

    NOT_OPENED,
}

/**
 * DIAGISSUE01_THE_REPORT_GOES_WITH_THE_ISSUE_V1: copies [report] first, so the
 * reader can paste it into the form's Diagnostic report field without coming
 * back to the app, then opens the prefilled bug form.
 */
internal fun openPrefilledDiagnosticGitHubIssue(
    context: Context,
    repository: DiagnosticGitHubRepository,
    environment: DiagnosticReportEnvironment,
    report: StagedDiagnosticReport,
): PrefilledDiagnosticIssueOutcome {
    val copied = copyDiagnosticReport(context, report)
    val url = buildPrefilledDiagnosticGitHubIssueUrl(repository, environment)
    // The GitHub app takes github.com links and drops the prefilled fields
    // (it shows its own template list), so the default browser is named, as
    // for polls and Reddit's preference page.
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .apply { defaultBrowserPackage(context)?.let(::setPackage) }
    val opened = runCatching {
        context.startActivity(intent)
        true
    }.getOrDefault(false)
    return when {
        !opened -> PrefilledDiagnosticIssueOutcome.NOT_OPENED
        copied -> PrefilledDiagnosticIssueOutcome.OPENED_REPORT_COPIED
        else -> PrefilledDiagnosticIssueOutcome.OPENED_REPORT_NOT_COPIED
    }
}

private fun diagnosticReportUri(
    context: Context,
    report: StagedDiagnosticReport,
): Uri? {
    if (!report.file.isFile || report.file.length() <= 0L) return null
    return runCatching {
        FileProvider.getUriForFile(
            context,
            "${context.packageName}.files",
            report.file,
        )
    }.getOrNull()
}

private fun defaultBrowserPackage(context: Context): String? =
    context.packageManager
        .resolveActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE),
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
        )
        ?.activityInfo
        ?.packageName
        ?.takeUnless { packageName -> packageName == "android" }

private fun urlEncode(value: String): String =
    URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

private fun reportToken(value: String): String =
    value
        .replace(Regex("[\\p{Cc}\\p{Cf}\\s]+"), "_")
        .take(MAX_REPORT_TOKEN_LENGTH)
        .ifBlank { "redacted" }

private fun safeEnvironmentText(value: String): String =
    value
        .replace(Regex("[\\p{Cc}\\p{Cf}]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(MAX_ENVIRONMENT_TEXT_LENGTH)

internal fun formatUtcTimestamp(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date(epochMs.coerceAtLeast(0L)))

private fun formatFileTimestamp(epochMs: Long): String =
    SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date(epochMs.coerceAtLeast(0L)))

internal const val DIAGNOSTIC_REPORT_DIRECTORY = "diagnostics_reports"
internal const val DIAGNOSTIC_REPORT_EVENT_WINDOW_DAYS = 14
internal const val DIAGNOSTIC_REPORT_EVENT_WINDOW_MS = DIAGNOSTIC_REPORT_EVENT_WINDOW_DAYS * 24L * 60L * 60L * 1000L
// GitHub refuses an issue body over 65 536 characters; the form's other fields need some room.
internal const val MAX_DIAGNOSTIC_REPORT_CHARS = 60_000
private const val EVENT_SECTION_HEADER_ROOM = 200
// DIAGAUDIT01_A_SHARED_REPORT_STAYS_FOR_AN_HOUR_V1
internal const val STAGED_DIAGNOSTIC_REPORT_KEEP_MS = 60L * 60L * 1000L
private const val GITHUB_BUG_REPORT_TEMPLATE = "bug_report.yml"
private const val MAX_REPORT_TOKEN_LENGTH = 160
private const val MAX_ENVIRONMENT_TEXT_LENGTH = 96
private val GITHUB_OWNER_PATTERN = Regex("[A-Za-z0-9-]{1,100}")
private val GITHUB_REPOSITORY_PATTERN = Regex("[A-Za-z0-9._-]{1,100}")
private val SUPPORT_EMAIL_PATTERN = Regex("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")

/** DIAGDETAIL01_MEDIA_COUNTS_GIVE_THE_FAILURE_RATE_V1: one line a day, counts only. */
private fun StringBuilder.appendMediaCounts(days: List<MediaOutcomeDay>?, generatedAtEpochMs: Long) {
    days ?: return
    val firstDay = utcDay(generatedAtEpochMs - DIAGNOSTIC_REPORT_EVENT_WINDOW_MS)
    appendLine()
    appendLine("[media_counts]")
    val shown = days.filter { it.day >= firstDay }.sortedBy { it.day }
    if (shown.isEmpty()) {
        appendLine("days=none")
        return
    }
    shown.forEach { day ->
        appendLine(
            "${day.day} video_started=${day.videoStarted} video_failed=${day.videoFailed} " +
                "image_loaded=${day.imageLoaded} image_failed=${day.imageFailed} " +
                "gif_loaded=${day.gifLoaded} gif_failed=${day.gifFailed}",
        )
    }
}
