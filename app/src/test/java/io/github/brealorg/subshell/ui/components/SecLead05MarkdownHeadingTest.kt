package io.github.brealorg.subshell.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** SECLEAD05_A_HEADING_IS_READ_IN_ONE_PASS_V1 (security audit run 1, lead 5). */
class SecLead05MarkdownHeadingTest {
    @Test(timeout = 5_000)
    fun aLongRunOfSpacesAfterAHashIsReadQuickly() {
        val line = "# a" + " ".repeat(20_000) + "b"
        val started = System.nanoTime()
        val blocks = promoteMarkdownHeadings(parseMarkdownBlocks(line))
        val millis = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $millis ms", millis < 1_000)
        val heading = blocks.single() as MarkdownBlock.Heading
        assertEquals(1, heading.level)
        assertTrue(heading.text.startsWith("a ") && heading.text.endsWith("b"))
    }

    @Test
    fun headingsReadAsBefore() {
        assertEquals(MarkdownAtxHeading(1, "Rules"), markdownAtxHeading("#Rules"))
        assertEquals(3, markdownAtxHeading("### Behavior ###")?.level)
        assertEquals("Behavior", markdownAtxHeading("### Behavior ###")?.text)
        assertEquals(MarkdownAtxHeading(6, "#x"), markdownAtxHeading("#######x"))
        // SECLEAD05REVIEW01: a hash right after the text is part of it ("# C#" is C#).
        assertEquals("C#", markdownAtxHeading("# C#")?.text)
        assertEquals("a #b", markdownAtxHeading("# a #b")?.text)
        assertEquals(null, markdownAtxHeading("plain"))
        assertEquals(null, markdownAtxHeading("# "))
    }

    // SECLEAD05REVIEW01_A_CLOSING_RUN_FOLLOWS_A_SPACE_V1
    @org.junit.Test
    fun aHashInsideTheLastWordStays() {
        org.junit.Assert.assertEquals("I love C#", markdownAtxHeading("# I love C#")?.text)
        org.junit.Assert.assertEquals("Title", markdownAtxHeading("## Title ##")?.text)
        org.junit.Assert.assertEquals("Title", markdownAtxHeading("## Title")?.text)
    }
}
