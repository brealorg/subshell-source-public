package io.github.brealorg.subshell.backup.sync

import io.github.brealorg.subshell.backup.SettingsBackupStore
import io.github.brealorg.subshell.backup.SettingsSnapshot
import io.github.brealorg.subshell.backup.SnapshotKind
import io.github.brealorg.subshell.backup.VaultDocument
import io.github.brealorg.subshell.ui.PortableBackupState
import io.github.brealorg.subshell.ui.SubshellSettings
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SECHARDEN07 (security audit run 1, h11): what a writer of the sync folder can do is bounded. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecHarden07SyncTest {
    private fun lists() = PortableBackupState(
        settings = SubshellSettings(),
        joinedCommunityIdsByAccount = emptyMap(),
        favoriteCommunityNamesByAccount = mapOf("me" to setOf("foo")),
        favoriteCustomFeedPathsByAccount = emptyMap(),
        hiddenCommunityNamesByAccount = emptyMap(),
        communityMutesByAccount = emptyMap(),
        postComposerDraftsByAccount = emptyMap(),
        moderatorSavedResponses = emptyList(),
        userTagsByAccount = emptyMap(),
    )

    private class CountingFolder : MemoryFolder() {
        val asked = mutableListOf<Pair<String, Int>>()
        override fun read(document: VaultDocument, maxChars: Int): String {
            asked += document.name to maxChars
            return super.read(document, maxChars)
        }
    }

    // SECHARDEN07_A_ROUND_READS_A_BOUNDED_FOLDER_V1
    @Test
    fun aRoundReadsItsOwnFileAndABoundedNumberOfOthers() {
        val folder = CountingFolder()
        repeat(SYNC_ROUND_MAX_FILES + 10) { index ->
            folder.files[syncFileName("peer$index")] = encodeSyncFile(SyncFile("peer$index", "Peer", 1_000, emptyList()))
        }
        folder.files[syncFileName("me-device")] = encodeSyncFile(SyncFile("me-device", "Me", 1_000, emptyList()))

        val plan = planDeviceSync(folder, "me-device", lists(), SyncModule.entries.toSet(), now = 2_000)

        assertEquals(syncFileName("me-device"), folder.asked.first().first)
        assertEquals(SYNC_ROUND_MAX_FILES + 1, folder.asked.size)
        assertEquals(SYNC_ROUND_MAX_FILES, plan.peers.size)
        // SECHARDEN07REVIEW01: files left out by the budget are not counted as unreadable.
        assertEquals(0, plan.unreadableFiles)
        assertTrue(folder.asked.all { (_, max) -> max <= SYNC_FILE_MAX_CHARS })
    }

    // SECHARDEN07_A_FILE_WITHOUT_A_TIME_HOLDS_NO_TOMBSTONE_V1
    @Test
    fun aPeerWrittenAtZeroKeepsNoTombstoneForever() {
        val key = SyncKey(SyncModule.FAVORITE_COMMUNITIES, "me", "gone")
        val old = SyncRecord(key, null, 1_000, "a")
        val now = 1_000 + 400L * 24 * 60 * 60 * 1_000
        assertTrue(mergeSyncRecords(listOf(old), now, peerWrittenAt = listOf(0L)).isEmpty())
        assertFalse(mergeSyncRecords(listOf(old), now, peerWrittenAt = listOf(500L)).isEmpty())
    }

    // SECHARDEN07_THE_FOLDER_NEVER_DELETES_A_SAFETY_SNAPSHOT_V1
    @Test
    fun aFolderTombstoneLeavesTheSafetySnapshot() {
        val directory = createTempDirectory("secharden07").toFile()
        try {
            var clock = 1_000L
            val store = SettingsBackupStore(directory = directory, appVersion = "1.0.12", deviceId = "phone", now = { clock++ })
            val safety = store.saveSafetySnapshot(
                name = "Before sync",
                settings = SubshellSettings(),
                joinedCommunityIdsByAccount = null,
                favoriteCommunityNamesByAccount = null,
                favoriteCustomFeedPathsByAccount = null,
                hiddenCommunityNamesByAccount = null,
                communityMutesByAccount = null,
                postComposerDraftsByAccount = null,
                moderatorSavedResponses = null,
                userTagsByAccount = null,
                savedSearchesByAccount = null,
                watchedCommunityNamesByAccount = null,
            )
            val manual = store.saveCurrent("Mine", SubshellSettings())

            store.mergeSnapshots(emptyList(), tombstones = mapOf(safety.id to 5_000L, manual.id to 5_000L))

            assertEquals(listOf(SnapshotKind.SAFETY), store.listSnapshots().map(SettingsSnapshot::kind))
        } finally {
            directory.deleteRecursively()
        }
    }
}
