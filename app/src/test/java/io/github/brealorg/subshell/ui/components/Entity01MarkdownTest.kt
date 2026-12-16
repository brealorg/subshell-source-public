package io.github.brealorg.subshell.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ENTITY01_* (a post body showed "&#x200B;", r/soccer 2026-12-12). */
class Entity01MarkdownTest {
    private fun rendered(source: String) = markdownStyledAnnotatedString(
        source = source,
        linkColor = Color.Blue,
        codeBackground = Color.Gray,
        codeFontFamily = FontFamily.Monospace,
    )

    // ENTITY01_A_CHARACTER_REFERENCE_IS_ITS_CHARACTER_V1
    @Test
    fun characterReferencesShowTheirCharacters() {
        assertEquals("Tom & Jerry ’s <3  x", rendered("Tom &amp; Jerry &#x2019;s &lt;3 &nbsp;x").text)
        assertEquals("café", rendered("caf&#233;").text)
    }

    @Test
    fun textThatOnlyLooksLikeAReferenceStaysAsTyped() {
        assertEquals("AT&T & co &#xZZ; &bogus;", rendered("AT&T & co &#xZZ; &bogus;").text)
        assertEquals("&#xD800;", rendered("&#xD800;").text)
    }

    @Test
    fun codeKeepsItsReferencesAsTyped() {
        assertEquals("&amp;", rendered("`&amp;`").text)
    }

    @Test
    fun anEscapedAmpersandIsNotAReference() {
        assertEquals("&amp;", rendered("\\&amp;").text)
    }

    // ENTITY01_A_SPACER_LINE_IS_A_BLANK_LINE_V1
    @Test
    fun aSpacerLineSeparatesParagraphsAndShowsNothing() {
        val blocks = parseMarkdownBlocks("First\n&#x200B;\nSecond")
        assertEquals(listOf(MarkdownBlock.Paragraph("First"), MarkdownBlock.Paragraph("Second")), blocks)
        assertEquals(emptyList<MarkdownBlock>(), parseMarkdownBlocks("&#x200B;"))
    }

    @Test
    fun aBodyOfOnlySpacersHasNothingToShow() {
        assertFalse("&#x200B;".hasMarkdownToShow())
        assertFalse("&#x200B;\n\n&nbsp; ​".hasMarkdownToShow())
        assertFalse("".hasMarkdownToShow())
        assertTrue("&#x200B;\n\nGoal!".hasMarkdownToShow())
        assertTrue("&amp;".hasMarkdownToShow())
    }
}
