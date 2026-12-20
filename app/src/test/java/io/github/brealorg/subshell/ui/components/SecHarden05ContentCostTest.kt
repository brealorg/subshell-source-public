package io.github.brealorg.subshell.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import io.github.brealorg.subshell.data.linkpreview.htmlDocumentTitle
import io.github.brealorg.subshell.data.linkpreview.isBlockedPreviewAddress
import io.github.brealorg.subshell.model.markdownLinkTargetsForRenderedText
import io.github.brealorg.subshell.model.parseRedditMediaPlaceholders
import io.github.brealorg.subshell.ui.RedditTarget
import io.github.brealorg.subshell.ui.leavesForThePlatform
import io.github.brealorg.subshell.ui.newMessagePrefillFor
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SECHARDEN05 (security audit run 1, h13, h14, h18): content costs what it is, not its square. */
class SecHarden05ContentCostTest {
    private fun render(source: String) = markdownStyledAnnotatedString(
        source = source,
        linkColor = Color.Blue,
        codeBackground = Color.Gray,
        codeFontFamily = FontFamily.Monospace,
    ).text

    // The three linear-time budgets below are this thread's CPU time, not the wall clock: in a land
    // the whole suite loads the machine (one went over 5 s there on 2026-12-18, 0.8 s alone).
    private fun cpuMillis(block: () -> Unit): Long {
        val cpu = java.lang.management.ManagementFactory.getThreadMXBean()
        val started = cpu.currentThreadCpuTime
        block()
        return (cpu.currentThreadCpuTime - started) / 1_000_000
    }

    // SECHARDEN05_INLINE_MARKUP_IS_READ_IN_LINEAR_TIME_V1
    @Test(timeout = 60_000)
    fun aLongPostOfUnclosedMarkupRendersQuickly() {
        val spentMs = cpuMillis {
            listOf("**", "~~", "[", "`", "*", "_", "!<", "***").forEach { opener ->
                val source = "$opener a ".repeat(40_000)
                assertTrue(opener, render(source).isNotEmpty())
            }
        }
        assertTrue("$spentMs ms of CPU", spentMs < 5_000)
    }

    @Test
    fun inlineMarkupReadsAsBefore() {
        assertEquals("bold and italic and strike", render("**bold** and *italic* and ~~strike~~"))
        assertEquals("a _b c", render("a _b c"))
        assertEquals("under score", render("_under_ score"))
        assertEquals("** open", render("** open"))
        assertEquals("x * y * z", render("x * y * z"))
        assertEquals("code and more", render("`code` and more"))
        assertEquals("rules", render("[rules](https://example.com/r)"))
        assertEquals("snake_case_name", render("snake_case_name"))
    }

    // SECHARDEN05_A_RUN_OF_BRACKETS_IS_READ_ONCE_V1
    @Test(timeout = 60_000)
    fun aRunOfBracketsIsReadOnce() {
        val spentMs = cpuMillis {
            val brackets = "[".repeat(50_000)
            assertTrue(markdownLinkTargetsForRenderedText(brackets, brackets).isEmpty())
            assertTrue(parseRedditMediaPlaceholders("![".repeat(50_000)).isEmpty())
        }
        assertTrue("$spentMs ms of CPU", spentMs < 5_000)
        val inner = markdownLinkTargetsForRenderedText("[[x](https://example.com/x)", "[x")
        assertEquals(listOf("https://example.com/x"), inner.map { it.url })
    }

    // SECHARDEN05_A_TITLE_IS_READ_IN_ONE_PASS_V1
    @Test(timeout = 60_000)
    fun aTitleIsReadInOnePass() {
        assertEquals("Hello", htmlDocumentTitle("<html><head><TITLE lang=\"en\">Hello</title ></head>"))
        assertEquals("A", htmlDocumentTitle("<title>A</title><title>B</title>"))
        assertNull(htmlDocumentTitle("<titles>x</titles>"))
        assertNull(htmlDocumentTitle("<title>never closed"))
        val spentMs = cpuMillis { assertNull(htmlDocumentTitle("<title>".repeat(70_000))) }
        assertTrue("$spentMs ms of CPU", spentMs < 5_000)
    }

    // SECHARDEN05_SPECIAL_PURPOSE_RANGES_ARE_BLOCKED_V1
    @Test
    fun specialPurposeAndTeredoAddressesAreBlocked() {
        listOf("192.0.0.8", "192.0.2.1", "198.51.100.7", "203.0.113.9", "2001:0:4136:e378:8000:63bf:3fff:fdd2")
            .forEach { address -> assertTrue(address, isBlockedPreviewAddress(InetAddress.getByName(address))) }
        assertFalse(isBlockedPreviewAddress(InetAddress.getByName("93.184.216.34")))
        assertFalse(isBlockedPreviewAddress(InetAddress.getByName("2606:4700::6810:84e5")))
    }

    // SECHARDEN05_ONLY_WEB_AND_MAIL_LINKS_LEAVE_THE_APP_V1
    @Test
    fun onlyWebAndMailLinksLeaveTheApp() {
        assertTrue(leavesForThePlatform("https://example.com"))
        assertTrue(leavesForThePlatform("HTTP://example.com"))
        assertTrue(leavesForThePlatform("mailto:a@example.com"))
        listOf("intent://x#Intent;end", "file:///sdcard/x", "content://x/y", "javascript:alert(1)", "market://details?id=x")
            .forEach { uri -> assertFalse(uri, leavesForThePlatform(uri)) }
    }

    // SECHARDEN05_A_LINK_FILLED_MESSAGE_SAYS_SO_V1
    @Test
    fun aComposeLinkMarksItsMessage() {
        assertTrue(newMessagePrefillFor(RedditTarget.Compose(recipient = "alice", subject = "Hi", message = "There")).fromLink)
    }

    // SECHARDEN05_A_SAVED_FILE_HAS_A_SIZE_LIMIT_V1
    @Test
    fun aSaveStopsAtItsLimit() {
        val file = java.io.File.createTempFile("sec-harden", ".bin")
        try {
            val streamed = io.github.brealorg.subshell.media.streamToFileKeepingLeadingBytes(
                ByteArray(10_000).inputStream(),
                file,
                leadingCount = 16,
                maxBytes = 4_096L,
            )
            assertTrue(streamed.tooLarge)
            assertTrue(file.length() <= 4_096L)
        } finally {
            file.delete()
        }
    }
}
