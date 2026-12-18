package io.github.brealorg.subshell.data.diagnostics

import android.content.Context
import io.github.brealorg.subshell.BuildConfig
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.error.FailureDetails
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/*
 * DIAGDETAIL02_A_DETAILED_LOG_IS_A_CHOICE_V1 (owner 2026-12-17: "en privat log som vi har nå og en
 * 'jeg bryr meg ikke, her er loggen min med detaljer'"): beside the private report, a reader can
 * turn on a detailed log that keeps what the private one leaves out: web addresses (without their
 * query), post and video IDs, community names, exception texts and full stack traces. It is off
 * by default, on for 24 hours or always on, and every way in passes a warning.
 *
 * DIAGDETAIL02_SECRETS_AND_WORDS_NEVER_GO_IN_V1: whatever is on, these are never kept: tokens,
 * cookies, passwords, Client IDs, signatures and the query of any address (they carry the
 * signatures), JSON bodies quoted in exception texts, and the content of messages, chats or
 * Modmail (nothing here reads them; only scope keys, addresses and exceptions come in). A search
 * key keeps its name and loses the typed text.
 *
 * DIAGDETAIL02_THE_LOG_IS_SEALED_AND_LOCAL_V1: each entry is sealed on its own with the cache key
 * (place file/detailed-log), in no_backup; an entry that cannot be sealed is not written. The log
 * is never in a backup, goes with a logout and with Clear, and is deleted when it is turned off.
 * DIAGDETAIL02_THE_LOG_ROLLS_V1: at most 14 days and [MAX_LOG_BYTES]; the oldest go first.
 * REVIEW114_THE_LOG_ROLLS_WHILE_IT_IS_WRITTEN_V1 (review of everything since 1.0.14): entries past
 * 14 days were only left out when the log was read and the file was trimmed only past its size,
 * so a quiet log kept months; the first entry of each day now trims the file by age too.
 * REVIEW114_NO_COPY_OUTLIVES_THE_LOG_V1: a shared log is staged as plain text in the cache; turning
 * the log off, its day ending, a logout and Clear take every staged copy of it with the entries.
 */

internal enum class DetailedLogMode(val token: String) {
    OFF("off"),
    DAY("on_24h"),
    ALWAYS("always"),
}

internal data class DetailedLogState(
    val mode: DetailedLogMode = DetailedLogMode.OFF,
    /** Set for [DetailedLogMode.DAY]: when it turns itself off. */
    val untilEpochMs: Long? = null,
) {
    val on: Boolean get() = mode != DetailedLogMode.OFF
}

internal data class DetailedLogStatus(
    val mode: DetailedLogMode,
    val entries: Int,
)

internal data class DetailedLogEntry(
    val timestampEpochMs: Long,
    val versionCode: Long,
    /** What happened, a fixed name ("event viewport_error_presented", "video_error", "crash"). */
    val kind: String,
    val scope: String? = null,
    val url: String? = null,
    val detail: String? = null,
    val errorClasses: String? = null,
    val message: String? = null,
    val trace: String? = null,
)

/** What the warning before sharing names: how much of each kind the log holds. */
internal data class DetailedLogSummary(
    val entries: Int,
    val addresses: Int,
    val communities: Int,
    val postIds: Int,
    val traces: Int,
)

internal class DetailedDiagnosticLog(
    private val directory: File,
    private val seal: CachePayloadSeal,
    private val now: () -> Long = System::currentTimeMillis,
    /** Where shares are staged ([DIAGNOSTIC_REPORT_DIRECTORY] in the cache); its detailed copies go with the entries. */
    private val stagedReports: File? = null,
) {
    /** When the file was last trimmed by age in this process; the first entry after a day trims it. */
    private var trimmedByAgeAt = 0L

    private val modeFile get() = File(directory, MODE_FILE_NAME)
    private val logFile get() = File(directory, LOG_FILE_NAME)

    /** The mode in force; a day that has passed turns the log off and deletes it. */
    fun state(): DetailedLogState = synchronized(LOCK) {
        val stored = readMode()
        if (stored.mode == DetailedLogMode.DAY && (stored.untilEpochMs ?: 0L) <= now()) {
            writeMode(DetailedLogState())
            deleteEntriesLocked()
            DetailedLogState()
        } else {
            stored
        }
    }

    fun turnOnForADay(): DetailedLogState = synchronized(LOCK) {
        DetailedLogState(DetailedLogMode.DAY, now() + DAY_MS).also(::writeMode)
    }

    fun keepOn(): DetailedLogState = synchronized(LOCK) {
        DetailedLogState(DetailedLogMode.ALWAYS).also(::writeMode)
    }

    fun turnOff(): DetailedLogState = synchronized(LOCK) {
        writeMode(DetailedLogState())
        deleteEntriesLocked()
        DetailedLogState()
    }

    /** Clear and logout: the entries go, the reader's choice stays. */
    fun clearEntries() = synchronized(LOCK) { deleteEntriesLocked() }

    fun record(entry: DetailedLogEntry) = synchronized(LOCK) {
        if (!state().on) return@synchronized
        val sealed = seal.seal(encode(scrubbed(entry)), PLACE)
        if (sealed.startsWith(CachePayloadSeal.UNAVAILABLE_PREFIX) || '\n' in sealed) return@synchronized
        bestEffort {
            directory.mkdirs()
            FileOutputStream(logFile, true).use { output ->
                output.write((sealed + "\n").toByteArray(Charsets.UTF_8))
            }
            val time = now()
            if (logFile.length() > MAX_LOG_BYTES || time - trimmedByAgeAt >= DAY_MS) {
                trimmedByAgeAt = time
                trimLocked()
            }
        }
    }

    fun entries(): List<DetailedLogEntry> = synchronized(LOCK) {
        if (!state().on) return@synchronized emptyList()
        val oldest = now() - KEPT_MS
        readEntriesLocked().filter { it.timestampEpochMs >= oldest }
    }

    fun status(): DetailedLogStatus = synchronized(LOCK) {
        DetailedLogStatus(state().mode, entries().size)
    }

    private fun readEntriesLocked(): List<DetailedLogEntry> = runCatching {
        if (!logFile.isFile || logFile.length() > MAX_LOG_BYTES * 2) return@runCatching emptyList()
        logFile.readLines(Charsets.UTF_8).mapNotNull { line ->
            if (line.isBlank()) return@mapNotNull null
            if (seal.encrypts && !CachePayloadSeal.isSealed(line)) return@mapNotNull null
            runCatching { decode(seal.open(line, PLACE)) }.getOrNull()
        }
    }.getOrDefault(emptyList())

    private fun trimLocked() {
        val oldest = now() - KEPT_MS
        val kept = readEntriesLocked().filter { it.timestampEpochMs >= oldest }.toMutableList()
        val lines = kept.map { seal.seal(encode(it), PLACE) }.toMutableList()
        var size = lines.sumOf { it.length + 1L }
        while (lines.isNotEmpty() && size > MAX_LOG_BYTES * 3 / 4) {
            size -= lines.removeAt(0).length + 1L
        }
        val temporary = File(directory, "$LOG_FILE_NAME.tmp")
        FileOutputStream(temporary).use { output ->
            output.write(lines.joinToString(separator = "") { it + "\n" }.toByteArray(Charsets.UTF_8))
        }
        if (!temporary.renameTo(logFile)) temporary.delete()
    }

    private fun deleteEntriesLocked() {
        bestEffort { logFile.delete() }
        bestEffort { File(directory, "$LOG_FILE_NAME.tmp").delete() }
        bestEffort { stagedReports?.let(::deleteStagedDetailedCopies) }
    }

    private fun readMode(): DetailedLogState = runCatching {
        val text = modeFile.takeIf { it.isFile && it.length() in 1..64 }?.readText()?.trim()
            ?: return@runCatching DetailedLogState()
        when {
            text == DetailedLogMode.ALWAYS.token -> DetailedLogState(DetailedLogMode.ALWAYS)
            text.startsWith(DetailedLogMode.DAY.token + "|") ->
                text.substringAfter('|').toLongOrNull()
                    ?.let { DetailedLogState(DetailedLogMode.DAY, it) }
                    ?: DetailedLogState()
            else -> DetailedLogState()
        }
    }.getOrDefault(DetailedLogState())

    private fun writeMode(state: DetailedLogState) {
        bestEffort {
            directory.mkdirs()
            val text = when (state.mode) {
                DetailedLogMode.OFF -> DetailedLogMode.OFF.token
                DetailedLogMode.DAY -> "${DetailedLogMode.DAY.token}|${state.untilEpochMs ?: 0L}"
                DetailedLogMode.ALWAYS -> DetailedLogMode.ALWAYS.token
            }
            val temporary = File(directory, "$MODE_FILE_NAME.tmp")
            FileOutputStream(temporary).use { output ->
                output.write(text.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            if (!temporary.renameTo(modeFile)) temporary.delete()
        }
    }

    companion object {
        private val LOCK = Any()
        const val PLACE = "file/detailed-log"
        const val DIRECTORY = "diagnostics"
        private const val MODE_FILE_NAME = "detailed-mode-v1.txt"
        private const val LOG_FILE_NAME = "detailed-log-v1.log"
        const val DAY_MS = 24L * 60L * 60L * 1000L
        const val KEPT_MS = 14L * DAY_MS
        const val MAX_LOG_BYTES = 2L * 1024L * 1024L

        /** The name a shared copy is staged under ([stageDiagnosticReport]'s prefix). */
        const val STAGED_NAME_PREFIX = "subshell-detailed-log"

        fun of(context: Context): DetailedDiagnosticLog = DetailedDiagnosticLog(
            File(context.applicationContext.noBackupFilesDir, DIRECTORY),
            CachePayloadSeal.production(context.applicationContext),
            stagedReports = File(context.applicationContext.cacheDir, DIAGNOSTIC_REPORT_DIRECTORY),
        )
    }
}

/** REVIEW114_NO_COPY_OUTLIVES_THE_LOG_V1: every staged detailed copy, and the folder it leaves empty. */
internal fun deleteStagedDetailedCopies(stagedReports: File) {
    stagedReports.listFiles()?.forEach { folder ->
        if (!folder.isDirectory) return@forEach
        val copies = folder.listFiles()?.filter { it.isFile && it.name.startsWith(DetailedDiagnosticLog.STAGED_NAME_PREFIX) }
        if (copies.isNullOrEmpty()) return@forEach
        copies.forEach { copy -> bestEffort { copy.delete() } }
        if (folder.list().isNullOrEmpty()) bestEffort { folder.delete() }
    }
}

/** DIAGDETAIL02_SECRETS_AND_WORDS_NEVER_GO_IN_V1: every field passes through here before it is sealed. */
internal fun scrubbed(entry: DetailedLogEntry): DetailedLogEntry = entry.copy(
    kind = DetailedLogScrubber.scrub(entry.kind).take(80),
    scope = entry.scope?.let(DetailedLogScrubber::scope),
    url = entry.url?.let(DetailedLogScrubber::scrub)?.take(MAX_FIELD_CHARS),
    detail = entry.detail?.let(DetailedLogScrubber::scrub)?.take(MAX_FIELD_CHARS),
    errorClasses = entry.errorClasses?.let(DetailedLogScrubber::scrub)?.take(MAX_FIELD_CHARS),
    message = entry.message?.let(DetailedLogScrubber::message),
    trace = entry.trace?.let(DetailedLogScrubber::scrub)?.take(MAX_TRACE_CHARS),
)

internal object DetailedLogScrubber {
    private val addressQuery = Regex("""(?i)\b((?:https?|wss?)://[^\s?#"'<>|]+)[?#][^\s"'<>|]*""")
    private val authorization = Regex("""(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=-]+""")
    private val namedSecret = Regex(
        """(?i)\b(access_token|refresh_token|id_token|token_v2|token|client_id|client_secret|secret|password|""" +
            """passwd|authorization|cookie|set-cookie|session|reddit_session|code|state|sig|signature|key)""" +
            """(\s*[=:]\s*)("[^"]*"|[^\s&;,"'|]+)""",
    )
    private val jwt = Regex("""\beyJ[A-Za-z0-9_-]{4,}\.[A-Za-z0-9_-]{4,}(?:\.[A-Za-z0-9_-]+)?""")
    // A run of 20+ letters, digits, '-' or '_' with both letters and digits, outside a dotted
    // name (class names, file names): what a token, a key or a Client ID looks like. Reddit's
    // post, comment and media IDs are shorter.
    private val randomRun = Regex(
        """(?<![\w.$-])(?=[A-Za-z0-9_-]{20,}(?![\w.$-]))(?=[A-Za-z0-9_-]*[0-9])(?=[A-Za-z0-9_-]*[A-Za-z])[A-Za-z0-9_-]{20,}(?![\w.$-])""",
    )
    private val jsonInput = Regex("""(?is)(JSON input:).*""")
    // DIAGDETAIL02_THE_READER_IS_NEVER_NAMED_V1 (seen on the Pixel 6: Home's scope key carries
    // the account's stable id "reddit:<client>:<user id>"): the log says what was read, never who.
    private val accountStableId = Regex("""\b(reddit:[a-z_]+:)[A-Za-z0-9_]+""")
    private val accountFullname = Regex("""\bt2_[A-Za-z0-9]+""")
    // REVIEW114_NO_USER_IS_NAMED_V1 (review of everything since 1.0.14): the reader's own custom
    // feed ("custom-feed:…:/user/<reader>/m/<feed>") and own profile ("profile-posts:…:<reader>")
    // named the reader. The warning promises addresses, post IDs and community names, never
    // people, so every username goes: in a path, as u/name, and as a profile key's last part.
    private val userPath = Regex("""(?i)(/(?:user|u)/)[A-Za-z0-9_-]+""")
    private val userMention = Regex("""(?i)(?<![A-Za-z0-9_/])(u/)[A-Za-z0-9_-]+""")

    fun scrub(text: String): String {
        var result = text
        result = addressQuery.replace(result) { match -> match.groupValues[1] + "?…" }
        result = jwt.replace(result, REDACTED)
        result = authorization.replace(result) { match -> match.groupValues[1] + " " + REDACTED }
        result = namedSecret.replace(result) { match -> match.groupValues[1] + match.groupValues[2] + REDACTED }
        result = randomRun.replace(result, REDACTED)
        result = accountStableId.replace(result) { match -> match.groupValues[1] + ACCOUNT }
        result = accountFullname.replace(result, "t2_$ACCOUNT")
        result = userPath.replace(result) { match -> match.groupValues[1] + USER }
        result = userMention.replace(result) { match -> match.groupValues[1] + USER }
        return result.replace('\u0000', ' ')
    }

    /** An exception text: JSON it quotes is cut away, the rest scrubbed and kept short. */
    fun message(text: String): String =
        scrub(jsonInput.replace(text) { match -> match.groupValues[1] + " [left out]" }).take(MAX_MESSAGE_CHARS)

    /** A scope key: a search keeps its name and loses what was typed. */
    fun scope(key: String): String {
        val head = key.substringBefore(':')
        return if ("search" in head.lowercase(Locale.ROOT) && ':' in key) {
            "$head:[search text left out]"
        } else if (head.lowercase(Locale.ROOT).startsWith("profile-") && ':' in key) {
            // A profile key ends with the username it shows ("profile-posts:<account>:<user>").
            scrub(key.substringBeforeLast(':')).take(MAX_FIELD_CHARS) + ":" + USER
        } else {
            scrub(key).take(MAX_FIELD_CHARS)
        }
    }

    const val REDACTED = "[redacted]"
    const val ACCOUNT = "[account]"
    const val USER = "[user]"
}

/** The counts the warning before sharing names. */
internal fun detailedLogSummary(entries: List<DetailedLogEntry>): DetailedLogSummary {
    val texts = entries.flatMap { listOfNotNull(it.scope, it.url, it.detail) }
    val communities = texts.flatMap { text -> COMMUNITY_NAME.findAll(text).map { it.groupValues[1].lowercase(Locale.ROOT) } }
        .toSet()
    val posts = texts.flatMap { text ->
        (POST_FULLNAME.findAll(text).map { it.groupValues[1] } + POST_PATH.findAll(text).map { it.groupValues[1] })
    }.map { it.lowercase(Locale.ROOT) }.toSet()
    return DetailedLogSummary(
        entries = entries.size,
        addresses = entries.count { it.url != null } +
            entries.sumOf { entry -> listOfNotNull(entry.scope, entry.detail, entry.message).sumOf { ADDRESS.findAll(it).count() } },
        communities = communities.size,
        postIds = posts.size,
        traces = entries.count { it.trace != null },
    )
}

/** The text shared, and shown under "Show what is sent". */
internal fun renderDetailedLog(
    entries: List<DetailedLogEntry>,
    environment: DiagnosticReportEnvironment,
    generatedAtEpochMs: Long = System.currentTimeMillis(),
): String = buildString {
    appendLine("subshell detailed diagnostic log")
    appendLine("schema=DIAGDETAIL02_V1")
    appendLine("generated_utc=${formatUtcTimestamp(generatedAtEpochMs)}")
    appendLine("app_version=${environment.appVersionName} (${environment.appVersionCode})")
    appendLine("android=${environment.androidRelease} api=${environment.androidApi} build=${environment.androidBuildId}")
    appendLine("device=${environment.deviceManufacturer} ${environment.deviceModel}".trim())
    appendLine("note=This log shows what was read in the app (addresses, post IDs, community names).")
    appendLine("entries=${entries.size}")
    entries.sortedBy { it.timestampEpochMs }.forEach { entry ->
        appendLine()
        appendLine("${formatUtcTimestamp(entry.timestampEpochMs)} version=${entry.versionCode} ${entry.kind}")
        entry.scope?.let { appendLine("  scope: $it") }
        entry.url?.let { appendLine("  url: $it") }
        entry.detail?.let { appendLine("  detail: $it") }
        entry.errorClasses?.let { appendLine("  exception: $it") }
        entry.message?.let { appendLine("  message: $it") }
        entry.trace?.let { trace -> trace.lineSequence().forEach { appendLine("  $it") } }
    }
}

private fun encode(entry: DetailedLogEntry): String = listOf(
    "D1",
    entry.timestampEpochMs.toString(),
    entry.versionCode.toString(),
    entry.kind,
    entry.scope,
    entry.url,
    entry.detail,
    entry.errorClasses,
    entry.message,
    entry.trace,
).joinToString("\t") { field -> field?.let(::escape) ?: "\u0001" }

private fun decode(text: String): DetailedLogEntry? {
    val parts = text.split('\t')
    if (parts.size != 10 || parts[0] != "D1") return null
    fun field(index: Int): String? = parts[index].takeUnless { it == "\u0001" }?.let(::unescape)
    return DetailedLogEntry(
        timestampEpochMs = parts[1].toLongOrNull() ?: return null,
        versionCode = parts[2].toLongOrNull() ?: return null,
        kind = field(3) ?: return null,
        scope = field(4),
        url = field(5),
        detail = field(6),
        errorClasses = field(7),
        message = field(8),
        trace = field(9),
    )
}

private fun escape(value: String): String =
    value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "").replace("\u0001", "")

private fun unescape(value: String): String {
    val out = StringBuilder(value.length)
    var index = 0
    while (index < value.length) {
        val char = value[index]
        if (char == '\\' && index + 1 < value.length) {
            when (value[index + 1]) {
                't' -> out.append('\t')
                'n' -> out.append('\n')
                else -> out.append(value[index + 1])
            }
            index += 2
        } else {
            out.append(char)
            index += 1
        }
    }
    return out.toString()
}

/**
 * DIAGDETAIL02_A_DETAILED_LOG_IS_A_CHOICE_V1: the process's one way in. Nothing is built or written
 * while the log is off ([isOn] is a field read); entries are written on a background thread of
 * their own, except a crash, which is written before the process goes.
 */
internal object DetailedDiagnostics {
    @Volatile
    private var log: DetailedDiagnosticLog? = null

    @Volatile
    private var executor: Executor? = null

    @Volatile
    var isOn: Boolean = false
        private set

    @Volatile
    private var untilEpochMs: Long? = null

    /** The mode last read, without the disk (Settings' row reads it while composing). */
    @Volatile
    var lastKnownState: DetailedLogState = DetailedLogState()
        private set

    fun install(context: Context) {
        if (log != null) return
        val appContext = context.applicationContext
        val single = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "detailed-diagnostics").apply { isDaemon = true }
        }
        executor = single
        single.execute {
            bestEffort {
                val opened = DetailedDiagnosticLog.of(appContext)
                // A test may have put its own log in meanwhile; it is kept.
                val installed = synchronized(this) { if (log == null) { log = opened; true } else false }
                if (installed) refresh()
            }
        }
    }

    /** Test seam. */
    internal fun installForTest(opened: DetailedDiagnosticLog?, runner: Executor = Executor { it.run() }) {
        synchronized(this) { log = opened }
        executor = runner
        isOn = false
        untilEpochMs = null
        lastKnownState = DetailedLogState()
        opened?.let { refresh() }
    }

    /** Reads the mode again (after a change, and when Diagnostics opens). Off the main thread. */
    fun refresh(): DetailedLogState {
        val state = log?.state() ?: DetailedLogState()
        isOn = state.on
        untilEpochMs = state.untilEpochMs
        lastKnownState = state
        return state
    }

    fun log(): DetailedDiagnosticLog? = log

    fun recordEvent(operation: DiagnosticOperation, scopeKey: String, details: FailureDetails?) {
        if (!isOn) return
        record(
            kind = "event " + operation.name.lowercase(Locale.ROOT),
            scope = scopeKey,
            detail = details?.let(::detailOf),
        )
    }

    fun record(
        kind: String,
        scope: String? = null,
        url: String? = null,
        detail: String? = null,
        error: Throwable? = null,
    ) {
        if (!isOn) return
        val target = log ?: return
        val runner = executor ?: return
        val entry = entryOf(kind, scope, url, detail, error, System.currentTimeMillis())
        bestEffort { runner.execute { expireIfDue(); bestEffort { target.record(entry) } } }
    }

    /** A crash: written at once, on the crashing thread, before Android takes the process. */
    fun recordNow(kind: String, error: Throwable) {
        if (!isOn) return
        val target = log ?: return
        bestEffort { target.record(entryOf(kind, null, null, null, error, System.currentTimeMillis())) }
    }

    private fun expireIfDue() {
        val until = untilEpochMs ?: return
        if (System.currentTimeMillis() >= until) refresh()
    }

    private fun entryOf(
        kind: String,
        scope: String?,
        url: String?,
        detail: String?,
        error: Throwable?,
        nowEpochMs: Long,
    ): DetailedLogEntry {
        val chain = error?.let { generateSequence(it) { cause -> cause.cause }.take(MAX_CHAIN).distinct().toList() }.orEmpty()
        return DetailedLogEntry(
            timestampEpochMs = nowEpochMs,
            versionCode = BuildConfig.VERSION_CODE.toLong(),
            kind = kind,
            scope = scope,
            url = url,
            detail = detail,
            errorClasses = chain.takeIf { it.isNotEmpty() }?.joinToString(" <- ") { it.javaClass.name },
            message = chain.mapNotNull { it.message?.takeIf(String::isNotBlank) }
                .takeIf { it.isNotEmpty() }
                ?.joinToString(" <- "),
            trace = error?.let(::traceOf),
        )
    }

    private fun traceOf(error: Throwable): String = buildString {
        generateSequence(error) { it.cause }.take(MAX_CHAIN).distinct().forEachIndexed { index, throwable ->
            if (index > 0) appendLine("Caused by: ${throwable.javaClass.name}")
            throwable.stackTrace.take(MAX_FRAMES).forEach { frame -> appendLine("at $frame") }
            if (throwable.stackTrace.size > MAX_FRAMES) appendLine("… ${throwable.stackTrace.size - MAX_FRAMES} more")
        }
    }.trimEnd()

    private fun detailOf(details: FailureDetails): String = listOfNotNull(
        details.httpStatusCode?.let { "http=$it" },
        details.transportKind?.let { "transport=${it.name.lowercase(Locale.ROOT)}" },
        details.protocolKind?.let { "protocol=${it.name.lowercase(Locale.ROOT)}" },
        details.localKind?.let { "local=${it.name.lowercase(Locale.ROOT)}" },
        details.providerCode?.let { "provider_code=${it.value}" },
        details.providerMessage?.let { "provider_message=${it.value}" },
        details.mediaCode?.let { "media_code=${it.value}" },
        details.jsonPath?.let { "json_path=${it.value}" },
        details.exceptionClass?.let { "exception=$it" },
        details.diagnosticDetail?.codeLocation?.let { "at=$it" },
    ).joinToString(" ").ifBlank { "none" }

    private const val MAX_CHAIN = 6
    private const val MAX_FRAMES = 60
}

private const val MAX_FIELD_CHARS = 600
private const val MAX_MESSAGE_CHARS = 400
private const val MAX_TRACE_CHARS = 24_000
private val COMMUNITY_NAME = Regex("""(?i)(?:^|[^A-Za-z0-9_])/?r/([A-Za-z0-9_]{2,21})""")
private val POST_FULLNAME = Regex("""\bt3_([a-z0-9]{3,12})\b""")
private val POST_PATH = Regex("""/comments/([a-z0-9]{3,12})""")
private val ADDRESS = Regex("""(?i)\bhttps?://""")
