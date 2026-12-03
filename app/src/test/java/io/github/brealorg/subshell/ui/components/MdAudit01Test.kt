package io.github.brealorg.subshell.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import io.github.brealorg.subshell.model.UrlCleaner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** MDAUDIT01_* (markdown review, 2026-12-01). */
class MdAudit01Test {
    private fun rendered(source: String) = markdownStyledAnnotatedString(
        source = source,
        linkColor = Color.Blue,
        codeBackground = Color.Gray,
        codeFontFamily = FontFamily.Monospace,
    )

    // MDAUDIT01_A_SPOILER_IS_NEVER_A_QUOTE_V1
    @Test
    fun aSpoilerWithTextAfterItStaysHidden() {
        val blocks = parseMarkdownBlocks(">!Snape kills Dumbledore!< lol, can't believe it")
        assertEquals(1, blocks.size)
        val paragraph = blocks.single() as MarkdownBlock.Paragraph
        val text = rendered(paragraph.text).text
        assertFalse(text, "Dumbledore" in text)
        assertTrue(text, "lol" in text)
    }

    @Test
    fun aSpoilerAfterAQuoteIsNotSwallowedByIt() {
        val blocks = parseMarkdownBlocks("> a quote\n>!the twist!<")
        assertEquals(listOf(MarkdownBlock.Quote("a quote"), MarkdownBlock.Spoiler("the twist")), blocks)
    }

    @Test
    fun twoSpoilersOnALineAreTwoAndTheTextBetweenShows() {
        val paragraph = parseMarkdownBlocks(">!a!< text >!b!<").single() as MarkdownBlock.Paragraph
        val text = rendered(paragraph.text).text
        assertTrue(text, "text" in text)
        assertFalse(text, "!<" in text)
    }

    // MDAUDIT01_A_SHORT_LINK_SHOWS_THE_WHOLE_HOST_V1
    @Test
    fun aShortenedLinkNeverCutsTheHostItOpens() {
        val lookAlike = "https://accounts.google.com.signin-verify-session.evil.example/login?id=1"
        assertNull(UrlCleaner.shortLabel(lookAlike))
        val withUser = "https://paypal.com@evil.example/some/very/long/path/that/keeps/going/on?x=1"
        assertTrue(UrlCleaner.shortLabel(withUser).orEmpty().startsWith("evil.example/"))
        val ordinary = "https://www.example.com/a/long/path/to/an/article/about/something?utm_source=x"
        assertTrue(UrlCleaner.shortLabel(ordinary).orEmpty().startsWith("example.com/a/long"))
    }

    // MDAUDIT01_AN_INDENT_UNDER_TEXT_IS_NOT_CODE_V1
    @Test
    fun aNestedListIsNotACodeBlock() {
        val blocks = parseMarkdownBlocks("* Pros\n    * cheap\n    * fast")
        assertTrue(blocks.toString(), blocks.none { it is MarkdownBlock.Code })
        assertEquals(1, blocks.size)
        assertEquals(listOf(MarkdownBlock.Code("let x = 1", null)), parseMarkdownBlocks("Code:\n\n    let x = 1").drop(1))
    }

    // MDAUDIT01_A_LINK_AFTER_AN_EXCLAMATION_STAYS_V1
    @Test
    fun aLinkRightAfterAnExclamationStays() {
        val text = rendered("That's insane![source](https://example.com/article)")
        assertEquals("That's insane!source", text.text)
        assertEquals(listOf("https://example.com/article"), text.renderedMarkdownLinks().map { it.url })
        // A Reddit media placeholder with no address is still dropped.
        assertEquals("gif: ", rendered("gif: ![gif](giphy|abc123)").text)
    }
}
