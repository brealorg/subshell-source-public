package io.github.brealorg.subshell.accountfilter

import io.github.brealorg.subshell.bestEffort
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.ui.AuthorFacts
import java.io.File

/**
 * FEEDFILTER04_AUTHOR_FACTS_OUTLIVE_A_RESTART_V1: what Reddit said about the authors the
 * account filter looked up, kept on the device for [AccountFilterFacts.TTL_MS] so a feed read
 * from the cache after a restart is filtered too. Public data, but the list says which feeds
 * were read, so the file is sealed like the other caches and lives in no_backup (never in a
 * backup). An unreadable, plain (once sealing works) or damaged file is an empty store.
 */
internal class AccountFactsStore(
    private val file: File,
    private val seal: CachePayloadSeal,
) {
    data class Entry(val name: String, val facts: AuthorFacts, val atMs: Long)

    fun read(nowMs: Long, ttlMs: Long): List<Entry> {
        val stored = runCatching { file.readText() }.getOrNull() ?: return emptyList()
        if (seal.encrypts && !CachePayloadSeal.isSealed(stored)) return emptyList()
        val plain = runCatching { seal.open(stored, PLACE) }.getOrNull() ?: return emptyList()
        return plain.lineSequence().mapNotNull(::decode).filter { nowMs - it.atMs in 0..ttlMs }.toList()
    }

    fun write(entries: List<Entry>) {
        val sealed = seal.seal(entries.joinToString("\n", transform = ::encode), PLACE)
        if (sealed.startsWith(CachePayloadSeal.UNAVAILABLE_PREFIX)) return
        bestEffort {
            file.parentFile?.mkdirs()
            val temporary = File(file.parentFile, file.name + ".tmp")
            temporary.writeText(sealed)
            if (!temporary.renameTo(file)) {
                file.writeText(sealed)
                temporary.delete()
            }
        }
    }

    private fun encode(entry: Entry): String = with(entry.facts) {
        listOf(
            entry.name,
            commentKarma,
            postKarma,
            createdEpochSeconds,
            if (admin) 1 else 0,
            when (noVisibleComments) { true -> 1; false -> 0; null -> "" },
            entry.atMs,
        ).joinToString("\t")
    }

    private fun decode(line: String): Entry? {
        val parts = line.split('\t')
        if (parts.size != 7 || parts[0].isBlank() || '\n' in parts[0]) return null
        return Entry(
            name = parts[0],
            facts = AuthorFacts(
                commentKarma = parts[1].toLongOrNull() ?: return null,
                postKarma = parts[2].toLongOrNull() ?: return null,
                createdEpochSeconds = parts[3].toLongOrNull() ?: return null,
                admin = parts[4] == "1",
                noVisibleComments = when (parts[5]) { "1" -> true; "0" -> false; else -> null },
            ),
            atMs = parts[6].toLongOrNull() ?: return null,
        )
    }

    companion object {
        const val PLACE = "file/account-facts"
        const val DIRECTORY = "account-facts-v1"
        const val FILE_NAME = "facts"
    }
}
