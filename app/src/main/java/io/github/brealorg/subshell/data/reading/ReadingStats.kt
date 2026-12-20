package io.github.brealorg.subshell.data.reading

import android.content.Context
import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// ISSUE268_READING_STATS_STAY_ON_THE_DEVICE_V1 (#268, owner): "Your reading"
// counts, per account and community, how often the reader opened it, how many
// of its posts they opened and how long it was on screen. Counts only, no
// titles or post IDs. Kept in no-backup storage (never in a backup, never
// sent), one bucket per day, for as long as the reader chose ([ReadingKeep]).
// Off by default; nothing is recorded while off, and turning it off deletes
// what was recorded.

/** The page's month, and how far back a community counts as opened. */
internal const val READING_STATS_WINDOW_DAYS = 30
internal const val READING_STATS_SUGGESTION_MIN_DAYS = 14

/** The Home feed's share of the time, kept apart from any community. */
internal const val READING_STATS_HOME_TARGET = "*home"

/**
 * USAGEKEEP01_THE_READER_CHOOSES_HOW_LONG_V1 (owner 2026-12-19): how long the counts are kept. 30 days
 * until the reader chooses more, so nobody who turned counting on before gets more stored unasked.
 */
internal enum class ReadingKeep(val stored: String) {
    DAYS_30("30d"),
    MONTHS_3("3m"),
    YEAR_1("1y"),
    UNTIL_DELETED("all"),
    ;

    /** The oldest day kept on [today]. A year holds twelve calendar months, the current one included. */
    fun firstDay(today: Long): Long {
        val date = LocalDate.ofEpochDay(today)
        return when (this) {
            DAYS_30 -> today - READING_STATS_WINDOW_DAYS + 1
            MONTHS_3 -> date.minusMonths(3).plusDays(1).toEpochDay()
            YEAR_1 -> date.minusYears(1).plusDays(1).toEpochDay()
            UNTIL_DELETED -> Long.MIN_VALUE
        }
    }

    companion object {
        fun of(stored: String?): ReadingKeep = entries.firstOrNull { it.stored == stored } ?: DAYS_30
    }
}

internal data class CommunityReading(
    val communityName: String,
    val opens: Int,
    val postOpens: Int,
    val seconds: Long,
)

/** What was read on one day. */
internal data class ReadingDay(
    val epochDay: Long,
    val homeSeconds: Long,
    /** Most time first. */
    val communities: List<CommunityReading>,
) {
    val totalSeconds: Long
        get() = homeSeconds + communities.sumOf(CommunityReading::seconds)
}

internal data class ReadingSummary(
    /** The day recording began or was last cleared; the oldest kept day once older ones are gone. */
    val sinceEpochDay: Long,
    /** How many days the summary covers: every kept day. */
    val days: Int,
    val homeSeconds: Long,
    /** Communities with any reading, most time first. */
    val communities: List<CommunityReading>,
    /**
     * YOUAUDIT01_UNREADABLE_COUNTS_SUGGEST_NOTHING_V1 (code review 2026-11-29): the days file
     * exists but could not be opened (Keystore not ready after a reboot); the counts are unknown,
     * not zero, so no community is called unread.
     */
    val unreadable: Boolean = false,
    /** YOUAUDIT01_READING_BELONGS_TO_ITS_ACCOUNT_V1: the account the summary was read for. */
    val accountStableId: String = "",
    /** The day the summary was read on. */
    val lastEpochDay: Long = sinceEpochDay + days - 1,
    /** The days with any reading, oldest first. */
    val byDay: List<ReadingDay> = emptyList(),
) {
    /** The first day the summary covers. */
    val firstEpochDay: Long
        get() = lastEpochDay - days + 1

    /** True once recording has run long enough to call a community unread. */
    val suggestionsReady: Boolean
        get() = !unreadable && days >= READING_STATS_SUGGESTION_MIN_DAYS

    /** The days a community must be unopened in to be suggested. */
    val suggestionDays: Int
        get() = days.coerceAtMost(READING_STATS_WINDOW_DAYS)

    // USAGEKEEP01_SUGGESTIONS_LOOK_AT_THIRTY_DAYS_V1: with counts kept for years, one visit long ago
    // would keep a community off the list for good.
    private val readLately: Set<String> by lazy {
        byDay.filter { it.epochDay > lastEpochDay - READING_STATS_WINDOW_DAYS }
            .flatMap(ReadingDay::communities)
            .mapTo(HashSet()) { it.communityName.lowercase() }
    }

    fun hasRead(communityName: String): Boolean = communityName.lowercase() in readLately
}

/**
 * The reading counts on this device. Every call reads or writes files, so
 * callers run it off the main thread.
 */
internal class ReadingStatsStore(
    directoryOf: () -> File,
    private val today: () -> Long = { LocalDate.now().toEpochDay() },
    sealOf: () -> CachePayloadSeal = { CachePayloadSeal.Plain },
) {
    constructor(
        directory: File,
        today: () -> Long = { LocalDate.now().toEpochDay() },
        sealOf: () -> CachePayloadSeal = { CachePayloadSeal.Plain },
    ) : this({ directory }, today, sealOf)

    // PRIVATECACHE02_READING_COUNTS_ARE_SEALED_V1: which communities the reader opens is private;
    // the days file goes through the seal (the Keystore is first touched on the store's own
    // thread, like the folder). The settings file holds only "on" and a day number.
    private val seal by lazy(sealOf)

    // ISSUE268_THE_READING_STORE_TOUCHES_NO_DISK_WHEN_MADE_V1: the folder (noBackupFilesDir,
    // a disk read the first time) is looked up by the first read or write, which runs on the
    // store's own thread, not when ReadingStatsEffect makes the store while composing (up to
    // 471 ms on the main thread at a cold start on the Pixel 6).
    private val directory by lazy(directoryOf)
    private val lock = Any()
    private val enabledState = MutableStateFlow<Boolean?>(null)
    private val keepState = MutableStateFlow(ReadingKeep.DAYS_30)
    private val revisionState = MutableStateFlow(0L)
    private var loaded: Loaded? = null

    /** Null until [load] has read the settings. */
    val enabled: StateFlow<Boolean?> = enabledState.asStateFlow()

    /** How long the counts are kept. */
    val keep: StateFlow<ReadingKeep> = keepState.asStateFlow()

    /** Moves on every change, so a page showing a summary reads it again. */
    val revision: StateFlow<Long> = revisionState.asStateFlow()

    fun load() {
        synchronized(lock) { state() }
    }

    fun setEnabled(enabled: Boolean) = synchronized(lock) {
        val current = state()
        if (current.enabled == enabled) return@synchronized
        // Turning it off deletes what was recorded; turning it on starts today.
        startOver(enabled, current.keep)
    }

    fun clear() = synchronized(lock) {
        val current = state()
        // SEALAUDIT01_CLEAR_REMOVES_A_DAYS_FILE_THAT_CANNOT_BE_OPENED_V1: a days file that cannot be
        // opened now is still the reader's history; Clear removes it too.
        startOver(current.enabled, current.keep)
    }

    /** Keeping less deletes what is older at once; keeping more deletes nothing from now on. */
    fun setKeep(keep: ReadingKeep) = synchronized(lock) {
        val current = state()
        if (current.keep == keep) return@synchronized
        val next = prune(current.copy(keep = keep), today())
        bestEffort { writeSettings(next) }
        adopt(next)
        revisionState.value += 1
    }

    fun record(
        accountStableId: String,
        target: String,
        opens: Int = 0,
        postOpens: Int = 0,
        seconds: Long = 0L,
    ) = synchronized(lock) {
        val current = state()
        if (!current.enabled || current.oldFileUnreadable) return@synchronized
        if (opens <= 0 && postOpens <= 0 && seconds <= 0L) return@synchronized
        val key = BucketKey(today(), accountKey(accountStableId), normalizeTarget(target) ?: return@synchronized)
        val month = monthOf(key.epochDay)
        // A month that exists but cannot be opened (the Keystore is not ready right after boot, or the
        // key is gone) is left alone and read again next time; it is not replaced by an empty one.
        val buckets = current.openMonth?.takeIf { it.month == month }?.buckets
            ?: current.unsaved[month] ?: readMonth(month) ?: return@synchronized
        val before = buckets[key] ?: Counts()
        val after = Counts(
            opens = before.opens + opens.coerceAtLeast(0),
            postOpens = before.postOpens + postOpens.coerceAtLeast(0),
            seconds = before.seconds + seconds.coerceAtLeast(0L),
        )
        val next = buckets + (key to after)
        loaded = current.copy(
            openMonth = MonthCounts(month, next),
            unsaved = writeOrKeep(current.unsaved + (month to next)),
        )
        revisionState.value += 1
    }

    /**
     * REVIEW115_COUNTS_THAT_COULD_NOT_BE_SAVED_ARE_TRIED_AGAIN_V1: writes [months] and returns those that
     * could not be written (the Keystore could not seal, the disk was full). They stay in memory past a
     * new day or month and are written with the next count.
     */
    private fun writeOrKeep(months: Map<YearMonth, Map<BucketKey, Counts>>): Map<YearMonth, Map<BucketKey, Counts>> =
        months.filterNot { (month, buckets) ->
            runCatching { writeMonth(month, buckets) }.getOrDefault(false).also { written -> if (written) markSealed() }
        }

    /**
     * USAGEKEEP01_ONLY_THE_MONTHS_SHOWN_ARE_READ_V1: five years took over three seconds to read on a
     * Pixel 6 for a chart of one week. The last 30 days are always read (the week, the month and the
     * suggestions need them); [yearsBack] adds its twelve months. [everything] reads all that is kept.
     */
    fun summary(
        accountStableId: String,
        yearsBack: Int? = null,
        everything: Boolean = yearsBack == null,
    ): ReadingSummary = synchronized(lock) {
        val current = state()
        val day = today()
        val firstDay = maxOf(current.sinceEpochDay, current.keep.firstDay(day))
        val account = accountKey(accountStableId)
        val recent = monthOf(day - READING_STATS_WINDOW_DAYS + 1)..monthOf(day)
        val year = yearsBack?.let { monthsOfYear(day, it) }.orEmpty()
        val months = if (current.enabled) {
            keptMonths(current, monthOf(firstDay)..monthOf(day)) { everything || it in recent || it in year }
        } else {
            emptyList()
        }
        val unreadable = current.oldFileUnreadable || months == null
        val byDay = months.orEmpty()
            .flatMap { it.entries }
            .filter { (key, _) -> key.account == account && key.epochDay in firstDay..day }
            .groupBy { it.key.epochDay }
            .toSortedMap()
            .map { (epochDay, entries) ->
                ReadingDay(
                    epochDay = epochDay,
                    homeSeconds = entries.filter { it.key.target == READING_STATS_HOME_TARGET }.sumOf { it.value.seconds },
                    communities = sumCommunities(
                        entries.filter { it.key.target != READING_STATS_HOME_TARGET }.map { (key, counts) ->
                            CommunityReading(key.target, counts.opens, counts.postOpens, counts.seconds)
                        },
                    ),
                )
            }
        ReadingSummary(
            sinceEpochDay = current.sinceEpochDay,
            days = (day - firstDay + 1).coerceAtLeast(1L).toInt(),
            homeSeconds = byDay.sumOf(ReadingDay::homeSeconds),
            communities = sumCommunities(byDay.flatMap(ReadingDay::communities)),
            unreadable = unreadable,
            accountStableId = accountStableId,
            lastEpochDay = day,
            byDay = byDay,
        )
    }

    /** The buckets of the [wanted] months among the [kept] ones; null when one of them cannot be opened. */
    private fun keptMonths(
        state: Loaded,
        kept: ClosedRange<YearMonth>,
        wanted: (YearMonth) -> Boolean,
    ): List<Map<BucketKey, Counts>>? {
        val inMemory = state.unsaved + listOfNotNull(state.openMonth?.let { it.month to it.buckets })
        val stored = monthFiles().filter { it in kept && wanted(it) && it !in inMemory }
        val read = stored.map { month -> readMonth(month) ?: return null }
        return read + inMemory.filterKeys { it in kept && wanted(it) }.values
    }

    /**
     * The settings, the month being counted and, once a day, the deletion of what is too old. Not kept
     * in memory while the older build's file cannot be opened, so the next call tries again.
     */
    private fun state(): Loaded {
        val day = today()
        loaded?.takeIf { it.prunedOn == day }?.let { return it }
        val read = loaded ?: readSettings()
        val next = when {
            !read.enabled -> read.copy(prunedOn = day)
            !moveOldFile() -> read.copy(oldFileUnreadable = true)
            else -> prune(read, day)
        }
        if (next.enabled && next.sinceEpochDay != read.sinceEpochDay) bestEffort { writeSettings(next) }
        adopt(next)
        return next
    }

    private fun adopt(next: Loaded) {
        loaded = next.takeUnless { it.oldFileUnreadable }
        enabledState.value = next.enabled
        keepState.value = next.keep
    }

    private fun startOver(enabled: Boolean, keep: ReadingKeep) {
        val day = today()
        val next = Loaded(enabled = enabled, sinceEpochDay = day, keep = keep, prunedOn = day)
        bestEffort { deleteCounts() }
        bestEffort { writeSettings(next) }
        adopt(next)
        revisionState.value += 1
    }

    /**
     * USAGEKEEP01_OLD_DAYS_ARE_DELETED_FROM_THE_FILES_V1: whole months go as files, unopened; only the
     * month the limit falls in is rewritten. The first kept day becomes the start, so a longer choice
     * later does not show the deleted days as days without reading.
     */
    private fun prune(state: Loaded, day: Long): Loaded {
        val firstDay = state.keep.firstDay(day)
        if (!state.enabled || firstDay <= state.sinceEpochDay) return state.copy(prunedOn = day)
        val firstMonth = monthOf(firstDay)
        bestEffort {
            monthFiles().filter { it < firstMonth }.forEach { fileOf(it).delete() }
            readMonth(firstMonth)?.let { buckets ->
                val kept = buckets.filterKeys { it.epochDay >= firstDay }
                if (kept.size != buckets.size && writeMonth(firstMonth, kept)) markSealed()
            }
        }
        val unsaved = state.unsaved.filterKeys { it >= firstMonth }
            .mapValues { (_, buckets) -> buckets.filterKeys { it.epochDay >= firstDay } }
        return state.copy(sinceEpochDay = firstDay, prunedOn = day, openMonth = null, unsaved = writeOrKeep(unsaved))
    }

    private fun readSettings(): Loaded {
        val settings = runCatching { File(directory, SETTINGS_FILE).readLines() }.getOrDefault(emptyList())
            .mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
            .toMap()
        return Loaded(
            enabled = settings["enabled"] == "true",
            sinceEpochDay = settings["since"]?.toLongOrNull() ?: today(),
            keep = ReadingKeep.of(settings["keep"]),
        )
    }

    private fun writeSettings(state: Loaded) {
        writeWhole(
            File(directory, SETTINGS_FILE),
            "enabled=${state.enabled}\nsince=${state.sinceEpochDay}\nkeep=${state.keep.stored}\n",
        )
    }

    // USAGEKEEP01_ONE_FILE_A_MONTH_V1: every count sealed and wrote the whole file again, about once a
    // minute while reading. With years of counts only the current month is written.
    private fun fileOf(month: YearMonth) = File(directory, "days-$month.log")

    private fun monthFiles(): List<YearMonth> =
        directory.list().orEmpty().mapNotNull { name ->
            MONTH_FILE_PATTERN.matchEntire(name)?.let { runCatching { YearMonth.parse(it.groupValues[1]) }.getOrNull() }
        }.sorted()

    private fun readMonth(month: YearMonth): Map<BucketKey, Counts>? {
        val file = fileOf(month)
        // Only its own days: a file put in another month's place counts for nothing.
        return if (file.isFile) readDays(file)?.filterKeys { monthOf(it.epochDay) == month } else emptyMap()
    }

    /** Null when the file exists but cannot be opened. */
    private fun readDays(file: File): Map<BucketKey, Counts>? {
        val lines = runCatching {
            val stored = file.readText()
            // SECHARDEN10_A_PLAIN_FILE_IS_REFUSED_AFTER_THE_SWEEP_V1: once the days file was
            // written sealed, a plain one is not the reader's; it counts as empty and the next
            // record replaces it.
            if (!CachePayloadSeal.isSealed(stored) && seal.encrypts && File(directory, DAYS_SEALED_MARKER).isFile) {
                emptyList()
            } else {
                seal.open(stored, CachePayloadSeal.PLACE_READING).lines()
            }
        }.getOrNull() ?: return null
        // The same few accounts and names stand on every line; each is checked once.
        val accounts = HashMap<String, Boolean>()
        val targets = HashMap<String, String?>()
        return lines.mapNotNull { decodeBucket(it, accounts, targets) }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, counts) ->
                Counts(counts.sumOf(Counts::opens), counts.sumOf(Counts::postOpens), counts.sumOf(Counts::seconds))
            }
    }

    /** False when nothing was written because the counts could not be sealed. */
    private fun writeMonth(month: YearMonth, buckets: Map<BucketKey, Counts>): Boolean {
        val file = fileOf(month)
        if (buckets.isEmpty()) return file.delete() || !file.exists()
        val text = buckets.entries.joinToString(separator = "\n", postfix = "\n") { (key, counts) ->
            listOf(
                RECORD_PREFIX,
                key.epochDay.toString(),
                key.account,
                key.target,
                counts.opens.toString(),
                counts.postOpens.toString(),
                counts.seconds.toString(),
            ).joinToString("|")
        }
        val stored = seal.seal(text, CachePayloadSeal.PLACE_READING)
        // SEALAUDIT01_A_FAILED_SEAL_KEEPS_THE_DAYS_FILE_V1: what cannot be sealed is not written; the
        // "could not seal" marker over the file lost every recorded day and blocked every later record.
        if (stored.startsWith(CachePayloadSeal.UNAVAILABLE_PREFIX)) return false
        writeWhole(file, stored)
        return true
    }

    private fun writeWhole(file: File, text: String) {
        directory.mkdirs()
        val temporary = File(directory, "${file.name}.tmp")
        temporary.writeText(text)
        if (!temporary.renameTo(file)) {
            file.writeText(text)
            temporary.delete()
        }
    }

    /** SECHARDEN10: the days are sealed now, so a plain file from here on is refused. */
    private fun markSealed() {
        if (seal.encrypts) bestEffort { File(directory, DAYS_SEALED_MARKER).writeText("sealed\n") }
    }

    /**
     * USAGEKEEP01_THE_OLD_FILE_MOVES_INTO_MONTHS_V1: builds up to 1.0.15 kept every day in one file. It
     * is split once and deleted last; until then nothing else is written, so a move that was cut short
     * is done again from the whole file and counts nothing twice. False when it could not be moved now.
     */
    private fun moveOldFile(): Boolean {
        val old = File(directory, OLD_DAYS_FILE)
        if (!old.isFile) return true
        return runCatching {
            val buckets = readDays(old) ?: return false
            val months = buckets.entries.groupBy { monthOf(it.key.epochDay) }
            val moved = months.all { (month, entries) -> writeMonth(month, entries.associate { it.key to it.value }) }
            if (moved && months.isNotEmpty()) markSealed()
            moved && old.delete()
        }.getOrDefault(false)
    }

    private fun deleteCounts() {
        directory.list().orEmpty()
            .filter { it.startsWith("days-") && it != DAYS_SEALED_MARKER }
            .forEach { File(directory, it).delete() }
    }

    private fun decodeBucket(
        line: String,
        accounts: MutableMap<String, Boolean>,
        targets: MutableMap<String, String?>,
    ): Pair<BucketKey, Counts>? {
        val parts = line.split('|')
        if (parts.size != 7 || parts[0] != RECORD_PREFIX) return null
        val day = parts[1].toLongOrNull() ?: return null
        val account = parts[2].takeIf { key -> accounts.getOrPut(key) { key.matches(ACCOUNT_KEY_PATTERN) } } ?: return null
        val target = targets.getOrPut(parts[3]) { normalizeTarget(parts[3]) } ?: return null
        val opens = parts[4].toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val postOpens = parts[5].toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val seconds = parts[6].toLongOrNull()?.takeIf { it >= 0L } ?: return null
        return BucketKey(day, account, target) to Counts(opens, postOpens, seconds)
    }

    private data class Loaded(
        val enabled: Boolean,
        val sinceEpochDay: Long,
        val keep: ReadingKeep,
        /** The day too old counts were last deleted; null before the first time. */
        val prunedOn: Long? = null,
        /** The month being counted, once something was counted in it. */
        val openMonth: MonthCounts? = null,
        /** Months with counts that are not in their file yet. */
        val unsaved: Map<YearMonth, Map<BucketKey, Counts>> = emptyMap(),
        /** The older build's file is there and could not be moved. */
        val oldFileUnreadable: Boolean = false,
    )

    private data class MonthCounts(val month: YearMonth, val buckets: Map<BucketKey, Counts>)

    private data class BucketKey(val epochDay: Long, val account: String, val target: String)

    private data class Counts(val opens: Int = 0, val postOpens: Int = 0, val seconds: Long = 0L)

    companion object {
        private const val SETTINGS_FILE = "settings-v1.txt"
        private const val OLD_DAYS_FILE = "days-v1.log"
        private val MONTH_FILE_PATTERN = Regex("days-([0-9]{4}-[0-9]{2})\\.log")
        private const val RECORD_PREFIX = "D"
        private val ACCOUNT_KEY_PATTERN = Regex("[0-9a-f]{16}")
        private val TARGET_PATTERN = Regex("[a-z0-9_]{1,64}")

        /** The account is kept as a short hash, so the file holds no account ID. */
        internal fun accountKey(accountStableId: String): String =
            MessageDigest.getInstance("SHA-256")
                .digest(accountStableId.toByteArray(Charsets.UTF_8))
                .take(8)
                .joinToString("") { byte -> "%02x".format(byte) }

        private fun monthOf(epochDay: Long): YearMonth = YearMonth.from(LocalDate.ofEpochDay(epochDay))

        internal fun normalizeTarget(target: String): String? {
            if (target == READING_STATS_HOME_TARGET) return target
            val name = target.trim().removePrefix("/").removePrefix("r/").lowercase()
            return name.takeIf { it.matches(TARGET_PATTERN) }
        }
    }
}

/** One store per process, in no-backup storage. */
internal object ReadingStats {
    @Volatile
    private var store: ReadingStatsStore? = null

    fun store(context: Context): ReadingStatsStore =
        store ?: synchronized(this) {
            store ?: context.applicationContext.let { appContext ->
                ReadingStatsStore(
                    directoryOf = { File(appContext.noBackupFilesDir, "reading") },
                    sealOf = { CachePayloadSeal.production(appContext) },
                )
            }.also { store = it }
        }

    internal fun installForTest(replacement: ReadingStatsStore?) {
        store = replacement
    }
}

private const val DAYS_SEALED_MARKER = "days-sealed-v1.marker"
