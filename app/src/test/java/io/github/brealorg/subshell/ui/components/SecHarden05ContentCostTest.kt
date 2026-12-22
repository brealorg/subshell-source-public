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

    // SECHARDEN05_LINEAR_TIME_IS_A_RATIO_NOT_A_BUDGET_V1: the three linear-time tests compare the
    // same work at two sizes, after a warm-up, both as this thread's CPU time. Linear code costs
    // about as much for four quarter runs as for one whole run; quadratic code four times as much.
    // An absolute budget failed under the whole suite twice: 5 s of wall clock on 2026-12-18 (0.8 s
    // alone), then 8.8 s of CPU time against 0.6 s alone in the 1.0.17 qualification (2026-12-22),
    // where a loaded JIT leaves the code interpreted for longer.
    private fun cpuMillis(block: () -> Unit): Long {
        val cpu = java.lang.management.ManagementFactory.getThreadMXBean()
        val started = cpu.currentThreadCpuTime
        block()
        return (cpu.currentThreadCpuTime - started) / 1_000_000
    }

    private fun assertLinear(whole: Int, work: (Int) -> Unit) {
        work(whole)
        val quarters = cpuMillis { repeat(4) { work(whole / 4) } }
        val once = cpuMillis { work(whole) }
        assertTrue(
            "$once ms for $whole against $quarters ms for four of ${whole / 4}",
            once < 2 * quarters + 250,
        )
    }

    // SECHARDEN05_INLINE_MARKUP_IS_READ_IN_LINEAR_TIME_V1
    @Test(timeout = 60_000)
    fun aLongPostOfUnclosedMarkupRendersQuickly() {
        assertLinear(40_000) { count ->
            listOf("**", "~~", "[", "`", "*", "_", "!<", "***").forEach { opener ->
                assertTrue(opener, render("$opener a ".repeat(count)).isNotEmpty())
            }
        }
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
        assertLinear(50_000) { count ->
            val brackets = "[".repeat(count)
            assertTrue(markdownLinkTargetsForRenderedText(brackets, brackets).isEmpty())
            assertTrue(parseRedditMediaPlaceholders("![".repeat(count)).isEmpty())
        }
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
        assertLinear(70_000) { count -> assertNull(htmlDocumentTitle("<title>".repeat(count))) }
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
