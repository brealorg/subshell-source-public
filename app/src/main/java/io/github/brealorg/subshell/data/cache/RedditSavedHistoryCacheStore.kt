package io.github.brealorg.subshell.data.cache

import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.RepositoryQueryKey
import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class RedditSavedHistoryCacheSnapshot(
    val items: List<RedditSavedHistoryItem>,
    val nextCursor: String?,
)

internal fun mergeRedditSavedHistoryItems(
    existing: List<RedditSavedHistoryItem>,
    incoming: List<RedditSavedHistoryItem>,
): List<RedditSavedHistoryItem> =
    (existing + incoming).distinctBy(RedditSavedHistoryItem::fullname)

/** Under noBackupFilesDir: the mixed Saved list, one folder per account (SAVEDAUDIT01). */
internal const val SAVED_HISTORY_CACHE_DIRECTORY = "reddit-saved-history-v1"

internal class RedditSavedHistoryCacheStore(
    private val directory: File,
    private val json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    },
    // PRIVATECACHE02_SAVED_HISTORY_FILES_ARE_SEALED_V1: what the reader saved, voted and hid is
    // stored through the seal; a file an older build wrote as plain text is read as it is and
    // sealed again on the first read.
    private val seal: CachePayloadSeal = CachePayloadSeal.Plain,
) {
    @Synchronized
    fun read(
        queryKey: RepositoryQueryKey,
    ): RedditSavedHistoryCacheSnapshot? {
        // SAVEDAUDIT01_LOGOUT_TAKES_THE_SAVED_LIST_V1: a file from before the per-account folders
        // is still read; the next write moves it.
        sealEveryFileOnce()
        val file = cacheFile(queryKey).takeIf(File::isFile)
            ?: legacyCacheFile(queryKey).takeIf(File::isFile)
            ?: return null

        // CACHE03_SAVED_HISTORY_STORAGE_FAULTS_V1: a file this build cannot
        // read is removed, so it does not stay in the way of every append.
        return runCatching {
            val stored = file.readText(StandardCharsets.UTF_8)
            // SECHARDEN10_A_PLAIN_FILE_IS_REFUSED_AFTER_THE_SWEEP_V1
            require(CachePayloadSeal.isSealed(stored) || !plainFilesRefused()) {
                "A plain saved-history file is refused once every file was sealed"
            }
            val decoded = json.decodeFromString(
                RedditSavedHistoryCacheDto.serializer(),
                seal.open(stored, CachePayloadSeal.PLACE_SAVED_HISTORY),
            )
            require(decoded.version == SAVED_HISTORY_CACHE_VERSION) {
                "Unsupported saved history cache version"
            }
            RedditSavedHistoryCacheSnapshot(
                items = decoded.items.map { it.toDomain() },
                nextCursor = decoded.nextCursor
                    ?.trim()
                    ?.takeIf(String::isNotEmpty),
            ).also { snapshot ->
                if (seal.encrypts && !stored.startsWith(seal.currentPrefix)) {
                    bestEffort { write(queryKey, snapshot) }
                }
            }
        }.getOrElse {
            file.delete()
            null
        }
    }

    @Synchronized
    fun replace(
        queryKey: RepositoryQueryKey,
        items: List<RedditSavedHistoryItem>,
        nextCursor: String?,
    ): RedditSavedHistoryCacheSnapshot {
        val snapshot = RedditSavedHistoryCacheSnapshot(
            items = items.distinctBy(RedditSavedHistoryItem::fullname),
            nextCursor = nextCursor?.trim()?.takeIf(String::isNotEmpty),
        )
        write(queryKey, snapshot)
        return snapshot
    }

    /**
     * SAVEDAUDIT01_A_REFRESH_KEEPS_THE_LOADED_TAIL_V1 (saved/history review 2026-12-01): a refresh
     * put page 1 in place of every page shown from the cache, and the reader scrolled deep in the
     * list was thrown back to the top. When page 1 ends on an item the cache holds, the cached
     * items after it and the cached cursor stay; otherwise page 1 replaces the list.
     */
    @Synchronized
    fun refresh(
        queryKey: RepositoryQueryKey,
        items: List<RedditSavedHistoryItem>,
        nextCursor: String?,
    ): RedditSavedHistoryCacheSnapshot {
        val existing = read(queryKey)
        val lastFresh = items.lastOrNull()?.fullname
        val at = if (existing == null || lastFresh == null || nextCursor.isNullOrBlank()) {
            -1
        } else {
            existing.items.indexOfFirst { it.fullname == lastFresh }
        }
        if (existing == null || at < 0) return replace(queryKey, items, nextCursor)
        val fresh = items.mapTo(hashSetOf()) { it.fullname }
        val snapshot = RedditSavedHistoryCacheSnapshot(
            items = (items + existing.items.drop(at + 1).filterNot { it.fullname in fresh })
                .distinctBy(RedditSavedHistoryItem::fullname),
            nextCursor = existing.nextCursor,
        )
        write(queryKey, snapshot)
        return snapshot
    }

    @Synchronized
    fun append(
        queryKey: RepositoryQueryKey,
        expectedCursor: String,
        items: List<RedditSavedHistoryItem>,
        nextCursor: String?,
    ): RedditSavedHistoryCacheSnapshot {
        val cursor = expectedCursor.trim().takeIf(String::isNotEmpty)
            ?: throw IllegalArgumentException("Saved history append cursor cannot be blank")
        val existing = read(queryKey)
            ?: throw SavedHistoryAppendNeedsRefreshException("Saved history append requires a cached refresh")
        if (existing.nextCursor != cursor) {
            throw SavedHistoryAppendNeedsRefreshException(
                "Saved history append cursor does not match the cached cursor",
            )
        }
        val snapshot = RedditSavedHistoryCacheSnapshot(
            items = mergeRedditSavedHistoryItems(
                existing = existing.items,
                incoming = items,
            ),
            nextCursor = nextCursor?.trim()?.takeIf(String::isNotEmpty),
        )
        write(queryKey, snapshot)
        return snapshot
    }

    @Synchronized
    fun clear(
        queryKey: RepositoryQueryKey,
    ) {
        cacheFile(queryKey).delete()
        legacyCacheFile(queryKey).delete()
    }

    /**
     * SAVEDAUDIT01_LOGOUT_TAKES_THE_SAVED_LIST_V1 (saved/history review 2026-12-01): logout removed
     * the account's Room rows (MED4A) but its whole Saved list stayed in these files for good, and
     * a later sign-in showed it first. Each account's files sit in their own folder, removed here;
     * files from before the folders cannot be told apart and are removed too (they are only cache).
     */
    @Synchronized
    fun removeAccount(accountStableId: String) {
        File(directory, sha256(accountFolderToken(accountStableId))).deleteRecursively()
        directory.listFiles { file -> file.isFile && file.name.endsWith(".json") }?.forEach(File::delete)
    }

    private fun write(
        queryKey: RepositoryQueryKey,
        snapshot: RedditSavedHistoryCacheSnapshot,
    ) {
        // CACHE03_SAVED_HISTORY_STORAGE_FAULTS_V1: local storage faults are
        // IOExceptions, which the loader reports as STORAGE (retryable), not
        // as a Reddit protocol failure.
        val target = cacheFile(queryKey)
        val folder = requireNotNull(target.parentFile)
        if (!folder.exists() && !folder.mkdirs()) {
            throw IOException("Could not create saved history cache directory")
        }
        val temp = File(
            folder,
            ".${target.name}.${System.nanoTime()}.tmp",
        )
        val encoded = seal.seal(
            json.encodeToString(
                RedditSavedHistoryCacheDto(
                    nextCursor = snapshot.nextCursor,
                    items = snapshot.items.map(RedditSavedHistoryCacheEntryDto::fromDomain),
                ),
            ),
            CachePayloadSeal.PLACE_SAVED_HISTORY,
        )
        try {
            FileOutputStream(temp).use { output ->
                OutputStreamWriter(output, StandardCharsets.UTF_8).use { writer ->
                    writer.write(encoded)
                    writer.flush()
                    output.fd.sync()
                }
            }
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) {
                    throw IOException("Could not atomically replace saved history cache")
                }
            }
            legacyCacheFile(queryKey).takeIf { it != target }?.delete()
        } finally {
            temp.delete()
        }
    }

    /**
     * SECHARDEN10_A_PLAIN_FILE_IS_REFUSED_AFTER_THE_SWEEP_V1 (security audit run 1, h09 for the
     * file places): a file an older build wrote as plain text was read as it is, so a plain file put
     * in the folder stood in for the sealed one. Once per store every file is sealed again; when
     * none is left plain a marker is written in the folder, and after it a plain file is refused
     * (read as damaged, removed). A file that cannot be sealed now keeps the marker away.
     */
    private var sweepDone = false

    private fun markerFile(): File = File(directory, SEALED_MARKER_FILE)

    private fun plainFilesRefused(): Boolean = seal.encrypts && markerFile().isFile

    private fun sealEveryFileOnce() {
        if (sweepDone) return
        sweepDone = true
        if (!seal.encrypts || markerFile().isFile) return
        var everyFileSealed = true
        directory.walkTopDown()
            .filter { file -> file.isFile && file.name.endsWith(".json") }
            .forEach { file ->
                val sealed = runCatching {
                    val stored = file.readText(StandardCharsets.UTF_8)
                    if (CachePayloadSeal.isSealed(stored)) return@runCatching true
                    val again = seal.seal(stored, CachePayloadSeal.PLACE_SAVED_HISTORY)
                    if (again.startsWith(CachePayloadSeal.UNAVAILABLE_PREFIX)) return@runCatching false
                    val temp = File(file.parentFile, ".${file.name}.${System.nanoTime()}.tmp")
                    try {
                        temp.writeText(again, StandardCharsets.UTF_8)
                        temp.renameTo(file) || run {
                            file.delete()
                            temp.renameTo(file)
                        }
                    } finally {
                        temp.delete()
                    }
                }.getOrDefault(false)
                if (!sealed) everyFileSealed = false
            }
        if (everyFileSealed) bestEffort {
            directory.mkdirs()
            markerFile().writeText("sealed\n")
        }
    }

    private fun cacheFile(
        queryKey: RepositoryQueryKey,
    ): File {
        val account = accountOfQueryKey(queryKey) ?: return legacyCacheFile(queryKey)
        return File(File(directory, sha256(account)), sha256(queryKey.value) + ".json")
    }

    private fun legacyCacheFile(queryKey: RepositoryQueryKey): File =
        File(directory, sha256(queryKey.value) + ".json")

    /** The account token scopedToAccount put in front of the key ("account|source|id|…"). */
    private fun accountOfQueryKey(queryKey: RepositoryQueryKey): String? {
        val parts = queryKey.value.split('|', limit = 4)
        return parts.getOrNull(2)?.takeIf { parts.size == 4 && parts[0] == "account" && it.isNotEmpty() }
    }

    /** As scopedToAccount writes the id into a key. */
    private fun accountFolderToken(accountStableId: String): String =
        accountStableId.trim().replace("%", "%25").replace("|", "%7c")

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
            .joinToString(separator = "") { byte ->
                "%02x".format(byte.toInt() and 0xff)
            }
}

@Serializable
private data class RedditSavedHistoryCacheDto(
    val version: Int = SAVED_HISTORY_CACHE_VERSION,
    val nextCursor: String? = null,
    val items: List<RedditSavedHistoryCacheEntryDto> = emptyList(),
)

@Serializable
private data class RedditSavedHistoryCacheEntryDto(
    val kind: String,
    val payload: String,
    val nsfw: Boolean = false,
) {
    fun toDomain(): RedditSavedHistoryItem = when (kind) {
        SAVED_HISTORY_POST -> RedditSavedHistoryItem.PostItem(
            post = SubshellCacheCodec.decodePost(payload),
        )
        SAVED_HISTORY_COMMENT -> RedditSavedHistoryItem.CommentItem(
            comment = SubshellCacheCodec.decodeProfileComment(payload),
            nsfw = nsfw,
        )
        else -> error("Unsupported saved history cache item kind")
    }

    companion object {
        fun fromDomain(
            item: RedditSavedHistoryItem,
        ): RedditSavedHistoryCacheEntryDto = when (item) {
            is RedditSavedHistoryItem.PostItem ->
                RedditSavedHistoryCacheEntryDto(
                    kind = SAVED_HISTORY_POST,
                    payload = SubshellCacheCodec.encodePost(item.post),
                )
            is RedditSavedHistoryItem.CommentItem ->
                RedditSavedHistoryCacheEntryDto(
                    kind = SAVED_HISTORY_COMMENT,
                    payload = SubshellCacheCodec.encodeProfileComment(item.comment),
                    nsfw = item.nsfw,
                )
        }
    }
}

private const val SAVED_HISTORY_CACHE_VERSION = 1
private const val SAVED_HISTORY_POST = "post"
private const val SAVED_HISTORY_COMMENT = "comment"

/**
 * LOW_DATA_SAVED_APPEND_WITHOUT_CACHE_REFRESHES_V1 (OCB-618): the cached
 * list an append continues is gone (an unreadable file is dropped) or was
 * replaced meanwhile. Not a Reddit protocol fault: the loader starts the list
 * again from the top.
 */
internal class SavedHistoryAppendNeedsRefreshException(message: String) : IllegalStateException(message)

private const val SEALED_MARKER_FILE = "sealed-v1.marker"
