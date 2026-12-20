package io.github.brealorg.subshell.data.cache
import io.github.brealorg.subshell.data.RepositoryQueryKey
import io.github.brealorg.subshell.data.SampleData
import io.github.brealorg.subshell.data.network.reddit.RedditSavedHistoryItem
import io.github.brealorg.subshell.data.reading.ReadingStatsStore
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SECHARDEN10_A_PLAIN_FILE_IS_REFUSED_AFTER_THE_SWEEP_V1 (security audit run 1, h09 file places). */
class SecHarden10FilePlacesTest {
    private val directory: File = Files.createTempDirectory("secharden10").toFile()
    private val key = RepositoryQueryKey("account|authenticated|reddit:me|saved|mixed")
    private val other = RepositoryQueryKey("account|authenticated|reddit:me|upvoted|mixed")
    private val items = listOf<RedditSavedHistoryItem>(RedditSavedHistoryItem.PostItem(SampleData.posts.first()))
    private val day = 20_000L

    @After
    fun clean() {
        directory.deleteRecursively()
    }

    private fun realSeal() = CipherCachePayloadSeal(SoftwareAesCipher(1))
    private fun jsonFiles() = directory.walkTopDown().filter { it.isFile && it.extension == "json" }.toList()

    @Test
    fun everyPlainSavedHistoryFileIsSealedAndThenAPlainOneIsRefused() {
        val older = RedditSavedHistoryCacheStore(directory)
        older.replace(key, items, nextCursor = null)
        older.replace(other, items, nextCursor = null)
        val plainCopy = jsonFiles().first { it.readText().isNotEmpty() }.readText()

        // One read seals every file, not only the one read, and records it.
        val store = RedditSavedHistoryCacheStore(directory, seal = realSeal())
        assertNotNull(store.read(key))
        assertTrue(jsonFiles().all { CachePayloadSeal.isSealed(it.readText()) })
        assertTrue(File(directory, "sealed-v1.marker").isFile)

        // A plain file put in place afterwards is not the reader's.
        jsonFiles().forEach { it.writeText(plainCopy) }
        assertNull(RedditSavedHistoryCacheStore(directory, seal = realSeal()).read(key))
    }

    @Test
    fun withoutAnEncryptingSealNoMarkerIsWrittenAndPlainFilesRead() {
        val plain = RedditSavedHistoryCacheStore(directory)
        plain.replace(key, items, nextCursor = null)
        assertNotNull(plain.read(key))
        assertFalse(File(directory, "sealed-v1.marker").isFile)
    }

    @Test
    fun aPlainDaysFileAfterASealedWriteCountsAsEmpty() {
        val older = ReadingStatsStore(directory, today = { day })
        older.load()
        older.setEnabled(true)
        older.record("reddit:a", "subshell", opens = 1, seconds = 30)
        val plain = File(directory, "days-2024-10.log").readText()

        val store = ReadingStatsStore(directory, today = { day }, sealOf = { realSeal() })
        store.load()
        // Before any sealed write the older plain file still reads.
        assertEquals("subshell", store.summary("reddit:a").communities.single().communityName)
        store.record("reddit:a", "subshell", opens = 1, seconds = 30)
        assertTrue(File(directory, "days-sealed-v1.marker").isFile)

        File(directory, "days-2024-10.log").writeText(plain.replace("subshell", "planted"))
        val again = ReadingStatsStore(directory, today = { day }, sealOf = { realSeal() })
        again.load()
        assertTrue(again.summary("reddit:a").communities.isEmpty())
    }
}
