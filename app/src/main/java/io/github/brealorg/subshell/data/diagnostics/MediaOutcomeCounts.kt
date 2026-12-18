package io.github.brealorg.subshell.data.diagnostics

import android.content.Context
import io.github.brealorg.subshell.bestEffort
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

internal enum class MediaOutcome {
    VIDEO_STARTED,
    VIDEO_FAILED,
    IMAGE_LOADED,
    IMAGE_FAILED,
    GIF_LOADED,
    GIF_FAILED,
}

internal data class MediaOutcomeDay(
    /** yyyy-MM-dd in UTC, as the report's timestamps. */
    val day: String,
    val videoStarted: Int = 0,
    val videoFailed: Int = 0,
    val imageLoaded: Int = 0,
    val imageFailed: Int = 0,
    val gifLoaded: Int = 0,
    val gifFailed: Int = 0,
) {
    fun plus(outcome: MediaOutcome, count: Int): MediaOutcomeDay = when (outcome) {
        MediaOutcome.VIDEO_STARTED -> copy(videoStarted = videoStarted + count)
        MediaOutcome.VIDEO_FAILED -> copy(videoFailed = videoFailed + count)
        MediaOutcome.IMAGE_LOADED -> copy(imageLoaded = imageLoaded + count)
        MediaOutcome.IMAGE_FAILED -> copy(imageFailed = imageFailed + count)
        MediaOutcome.GIF_LOADED -> copy(gifLoaded = gifLoaded + count)
        MediaOutcome.GIF_FAILED -> copy(gifFailed = gifFailed + count)
    }
}

/**
 * DIAGDETAIL01_MEDIA_COUNTS_GIVE_THE_FAILURE_RATE_V1 (diagnostic report review 2026-12-17): six
 * video failures in two weeks said nothing without the number that played. Videos started,
 * pictures and GIFs decoded, and their failures are counted per day, in memory, and written to
 * no-backup storage when the app leaves the front or a report is made. Counts only: no address,
 * no screen, no time of day. Fourteen days are kept, as many as a report shows.
 */
internal object MediaOutcomeCounts {
    private val pending = ConcurrentHashMap<Pair<String, MediaOutcome>, AtomicInteger>()
    private val lock = Any()

    @Volatile
    private var file: File? = null

    fun install(context: Context) {
        if (file == null) {
            file = File(File(context.applicationContext.noBackupFilesDir, DIAGNOSTIC_DIRECTORY), FILE_NAME)
        }
    }

    /** Test seam: counts go to [target] (null: none are written). */
    internal fun installFile(target: File?) {
        synchronized(lock) {
            pending.clear()
            file = target
        }
    }

    fun count(outcome: MediaOutcome, nowEpochMs: Long = System.currentTimeMillis()) {
        pending.getOrPut(utcDay(nowEpochMs) to outcome) { AtomicInteger() }.incrementAndGet()
    }

    /** Writes what was counted since the last write. Call off the main thread. */
    fun flush(nowEpochMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val target = file ?: return
            if (pending.isEmpty()) return
            val taken = pending.keys.toList().mapNotNull { key ->
                pending.remove(key)?.get()?.takeIf { it > 0 }?.let { key to it }
            }
            val days = readLocked(target).associateBy { it.day }.toMutableMap()
            taken.forEach { (key, count) ->
                val (day, outcome) = key
                days[day] = (days[day] ?: MediaOutcomeDay(day)).plus(outcome, count)
            }
            val firstKept = utcDay(nowEpochMs - KEPT_DAYS * DAY_MS)
            writeLocked(target, days.values.filter { it.day >= firstKept }.sortedBy { it.day })
        }
    }

    /** The stored days with today's counts written first. */
    fun read(nowEpochMs: Long = System.currentTimeMillis()): List<MediaOutcomeDay> {
        flush(nowEpochMs)
        return synchronized(lock) { file?.let(::readLocked).orEmpty() }
    }

    fun clear() {
        synchronized(lock) {
            pending.clear()
            file?.let { target -> bestEffort { target.delete() } }
        }
    }

    private fun readLocked(target: File): List<MediaOutcomeDay> = runCatching {
        if (!target.isFile || target.length() > MAX_FILE_BYTES) return@runCatching emptyList()
        target.readLines(Charsets.UTF_8).mapNotNull(::decode)
    }.getOrDefault(emptyList())

    private fun writeLocked(target: File, days: List<MediaOutcomeDay>) {
        bestEffort {
            target.parentFile?.mkdirs()
            val temporary = File(target.parentFile, target.name + ".tmp")
            FileOutputStream(temporary).use { output ->
                output.write(days.joinToString(separator = "") { encode(it) + "\n" }.toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            if (!temporary.renameTo(target)) temporary.delete()
        }
    }

    private fun encode(day: MediaOutcomeDay): String = with(day) {
        listOf(this.day, videoStarted, videoFailed, imageLoaded, imageFailed, gifLoaded, gifFailed).joinToString("|")
    }

    private fun decode(line: String): MediaOutcomeDay? {
        val parts = line.split('|')
        if (parts.size != 7 || !parts[0].matches(DAY_PATTERN)) return null
        val counts = parts.drop(1).map { it.toIntOrNull()?.takeIf { count -> count >= 0 } ?: return null }
        return MediaOutcomeDay(parts[0], counts[0], counts[1], counts[2], counts[3], counts[4], counts[5])
    }

    private const val DIAGNOSTIC_DIRECTORY = "diagnostics"
    private const val FILE_NAME = "media-counts-v1.txt"
    private const val KEPT_DAYS = 14L
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private const val MAX_FILE_BYTES = 64L * 1024L
    private val DAY_PATTERN = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
}

internal fun utcDay(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date(epochMs.coerceAtLeast(0L)))
