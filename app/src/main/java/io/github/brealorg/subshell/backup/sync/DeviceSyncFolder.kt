package io.github.brealorg.subshell.backup.sync

import io.github.brealorg.subshell.backup.BackupVaultFolder
import io.github.brealorg.subshell.backup.VaultDocument
import io.github.brealorg.subshell.ui.PortableBackupState

/** Another device seen in the folder, for the backup screen. */
internal data class SyncPeer(val deviceId: String, val label: String, val writtenAt: Long) {
    /**
     * SYNC02_A_CLOCK_AHEAD_IS_CLAMPED_AND_NAMED_V1: how far the device's last write lies in this
     * device's future; more than a few minutes means its clock runs ahead.
     */
    fun aheadMillis(now: Long): Long = writtenAt - now
}

/** SYNC02: a peer whose clock runs further ahead than this is named on the backup screen. */
internal const val SYNC_CLOCK_AHEAD_WARNING_MS = 5L * 60L * 1_000L

internal data class DeviceSyncPlan(
    val current: PortableBackupState,
    val merged: Map<SyncKey, SyncRecord>,
    val lists: SyncedLists,
    val counts: Map<SyncModule, SyncCount>,
    /** This device has no file in the folder yet: its first sync is shown before it applies. */
    val firstSync: Boolean,
    /** The scopes this device holds now; its file speaks for these only. */
    val scopes: Set<SyncScope>,
    /** This device's file already says exactly this; nothing to write. */
    val ownFileMatches: Boolean,
    val peers: List<SyncPeer>,
    /** Sync files that could not be read (a newer build, damage); they are left alone. */
    val unreadableFiles: Int,
)

internal fun syncFileName(deviceId: String): String = deviceId + SYNC_FILE_SUFFIX

/**
 * Plans one round. [ownOverride] is what this device last applied but could not write
 * (SYNC02_AN_UNWRITTEN_ROUND_IS_REMEMBERED_V1); it stands in for the file in the folder.
 */
internal fun planDeviceSync(
    folder: BackupVaultFolder,
    deviceId: String,
    current: PortableBackupState,
    modules: Set<SyncModule>,
    now: Long,
    ownOverride: SyncFile? = null,
): DeviceSyncPlan {
    // SECHARDEN07_A_ROUND_READS_A_BOUNDED_FOLDER_V1 (security audit run 1, h11): any writer of the
    // folder could plant any number of 4-million-character files, all held in memory at once. A
    // round reads this device's own file first, then at most [SYNC_ROUND_MAX_FILES] others and
    // [SYNC_ROUND_MAX_CHARS] in all; the rest count as files that could not be read.
    val documents = folder.list().filter { it.name.endsWith(SYNC_FILE_SUFFIX) }
        .sortedByDescending { it.name == syncFileName(deviceId) }
    var unreadable = 0
    var ownInFolder: SyncFile? = null
    val others = mutableListOf<SyncFile>()
    val budget = SyncReadBudget(ownName = syncFileName(deviceId))
    documents.forEach { document ->
        // SECHARDEN07REVIEW01: a file left out by the budget is not "unreadable" (the UI calls those damage).
        if (!budget.admits(document)) return@forEach
        val file = budget.read(folder, document)
        when {
            file == null -> unreadable += 1
            document.name == syncFileName(deviceId) -> ownInFolder = file
            file.deviceId != deviceId -> others += file
        }
    }
    val own = ownOverride ?: ownInFolder
    // SYNC02_A_DEVICE_SYNCS_ONLY_WHAT_IT_HOLDS_V1
    val scopes = syncScopesOf(current, modules)
    val items = syncItemsOf(current, modules).filterKeys { it.scope in scopes }
    val ownScopes = own?.coveredScopes.orEmpty()
    val known = own?.records?.filter { it.key.scope in scopes && it.key.scope in ownScopes }?.associateBy { it.key }.orEmpty()
    val continuing = items.filterKeys { it.scope in ownScopes }
    // SYNC02_FIRST_SYNC_LOCAL_DATA_IS_OLDEST_V1: a scope this device did not sync before.
    val firstTime = items.filterKeys { it.scope !in ownScopes }
        .map { (key, value) -> SyncRecord(key, value, FIRST_SYNC_UPDATED_AT, deviceId) }
    val mine = localChanges(continuing, known, now, deviceId) + firstTime
    // SYNC02_A_CLOCK_AHEAD_IS_CLAMPED_AND_NAMED_V1: a change dated in this device's future counts as now.
    val theirs = others.flatMap { file -> file.records }
        .filter { it.key.scope in scopes }
        .map { record -> if (record.updatedAt > now) record.copy(updatedAt = now) else record }
    val merged = mergeSyncRecords(known.values + mine + theirs, now, others.map { it.writtenAt })
    val ownFileMatches = ownOverride == null && ownInFolder != null &&
        ownInFolder.scopes == scopes && ownInFolder.records.toSet() == ownRecordsToWrite(merged).toSet()
    return DeviceSyncPlan(
        current = current,
        merged = merged,
        lists = syncedLists(items, merged, modules),
        counts = syncCounts(items, merged),
        firstSync = own == null,
        scopes = scopes,
        ownFileMatches = ownFileMatches,
        peers = others.map { SyncPeer(it.deviceId, it.deviceLabel, it.writtenAt) }.sortedByDescending { it.writtenAt },
        unreadableFiles = unreadable,
    )
}

/** The file this device writes for [plan]: the merged records of the scopes it holds. */
internal fun ownSyncFile(deviceId: String, deviceLabel: String, plan: DeviceSyncPlan, now: Long): SyncFile =
    SyncFile(deviceId, deviceLabel, now, ownRecordsToWrite(plan.merged), plan.scopes)

internal fun writeOwnSyncFile(folder: BackupVaultFolder, file: SyncFile): Boolean {
    val name = syncFileName(file.deviceId)
    val document: VaultDocument = folder.list().firstOrNull { it.name == name }
        ?: folder.create(name, "application/json")
    folder.write(document, encodeSyncFile(file))
    return true
}

/** The other devices that have written a sync file, and how many files could not be read. */
internal fun readSyncPeers(folder: BackupVaultFolder, deviceId: String): Pair<List<SyncPeer>, Int> {
    var unreadable = 0
    val budget = SyncReadBudget(ownName = syncFileName(deviceId))
    val peers = folder.list().filter { it.name.endsWith(SYNC_FILE_SUFFIX) && it.name != syncFileName(deviceId) }
        .filter(budget::admits)
        .mapNotNull { document ->
            val file = budget.read(folder, document)
            if (file == null) unreadable += 1
            file?.let { SyncPeer(it.deviceId, it.deviceLabel, it.writtenAt) }
        }
    return peers.sortedByDescending { it.writtenAt } to unreadable
}

internal const val SYNC_ROUND_MAX_FILES = 16
internal const val SYNC_ROUND_MAX_CHARS = 16_000_000

/** SECHARDEN07_A_ROUND_READS_A_BOUNDED_FOLDER_V1: what one round may still read. */
// SECHARDEN07REVIEW01_ONLY_THE_OWN_FILE_IS_READ_OUTSIDE_THE_BUDGET_V1 (review): the free read went to
// whichever file came first, a peer on a first sync.
private class SyncReadBudget(private val ownName: String) {
    private var others = 0
    private var charsLeft = SYNC_ROUND_MAX_CHARS

    /** Whether [document] is read this round; counts it when it is another device's. */
    fun admits(document: VaultDocument): Boolean {
        if (document.name == ownName) return true
        if (others >= SYNC_ROUND_MAX_FILES || charsLeft <= 0) return false
        others += 1
        return true
    }

    fun read(folder: BackupVaultFolder, document: VaultDocument): SyncFile? {
        val text = runCatching { folder.read(document, minOf(SYNC_FILE_MAX_CHARS, charsLeft)) }.getOrNull() ?: return null
        charsLeft -= text.length
        return runCatching { decodeSyncFileOrNull(text) }.getOrNull()
    }
}
