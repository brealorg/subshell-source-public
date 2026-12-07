package io.github.brealorg.subshell.auth

import android.content.Context
import io.github.brealorg.subshell.bestEffort
import java.io.File
import java.security.MessageDigest

/**
 * SECLEAD07_A_LOGOUT_FINISHES_ITS_CLEANUP_V1: one file per logout under way, written before the
 * account leaves the registry and removed once its derived copies are forgotten. Device-local
 * (no_backup); the file name is a digest, the account id is inside.
 */
internal class LogoutCleanupMarkers(context: Context) {
    private val folder = File(context.applicationContext.noBackupFilesDir, "logout-cleanup-v1")

    fun mark(accountStableId: String) {
        if (!folder.isDirectory && !folder.mkdirs()) return
        bestEffort { fileFor(accountStableId).writeText(accountStableId, Charsets.UTF_8) }
    }

    fun clear(accountStableId: String) {
        bestEffort { fileFor(accountStableId).delete() }
    }

    fun pending(): List<String> =
        folder.listFiles().orEmpty()
            .filter(File::isFile)
            .mapNotNull { file -> runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf(String::isNotBlank) }

    private fun fileFor(accountStableId: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(accountStableId.toByteArray(Charsets.UTF_8))
        return File(folder, digest.joinToString("") { "%02x".format(it) })
    }
}
