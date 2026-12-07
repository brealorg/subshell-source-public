package io.github.brealorg.subshell.data.diagnostics

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SECLEAD02_A_STAGED_REPORT_CANNOT_BE_GUESSED_V1 (security audit run 1, lead 2): the widget host
 * can have Subshell grant it a content URI it names, so a staged report's path must not follow
 * from the time it was made.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecLead02StagedReportNameTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val now = 1_780_000_000_000L

    @Test
    fun aReportsPathIsNotItsTime() {
        val root = File(context.cacheDir, "diagnostics_reports")
        val first = stageDiagnosticReport(context, "first", generatedAtEpochMs = now)
        val second = stageDiagnosticReport(context, "second", generatedAtEpochMs = now)

        assertNotEquals(root, first.file.parentFile)
        assertEquals(root, first.file.parentFile?.parentFile)
        assertTrue("a random folder", first.file.parentFile!!.name.length >= 32)
        assertNotEquals(first.file.parentFile, second.file.parentFile)
        assertTrue("the share sheet keeps a readable name", first.file.name.startsWith("subshell-diagnostic-"))
        assertEquals("first", first.file.readText())
        assertEquals("second", second.file.readText())
    }

    @Test
    fun anOldReportGoesWithItsFolder() {
        val old = stageDiagnosticReport(context, "old", generatedAtEpochMs = now)
        old.file.setLastModified(now)
        old.file.parentFile!!.setLastModified(now)
        stageDiagnosticReport(context, "new", generatedAtEpochMs = now + 2 * 60 * 60_000L)

        assertTrue(!old.file.parentFile!!.exists())
    }

    // SECLEAD02REVIEW01_A_FRESH_FOLDER_IS_NOT_SWEPT_V1: another staging's folder, made a moment ago
    // and still empty, is left alone.
    @Test
    fun aFreshEmptyFolderIsNotSwept() {
        val root = File(context.cacheDir, "diagnostics_reports").apply { mkdirs() }
        val fresh = File(root, "another-staging").apply { mkdirs() }
        fresh.setLastModified(now)
        stageDiagnosticReport(context, "mine", generatedAtEpochMs = now + 1_000L)

        assertTrue(fresh.isDirectory)
    }
}
