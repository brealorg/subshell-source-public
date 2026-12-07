package io.github.brealorg.subshell.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SECHARDEN04_THE_APP_CHECKS_THE_UPDATES_SIGNER_V1 (security audit run 1, h10). */
class SecHarden04UpdateSignerTest {
    private fun matches(
        archivePackage: String? = "io.github.brealorg.subshell",
        archiveVersionCode: Long = 271L,
        archiveSigners: Set<String> = setOf("old", "release"),
        installedSigners: Set<String> = setOf("release"),
        signersReadable: Boolean = true,
    ) = updateArchiveMatches(
        archivePackage = archivePackage,
        archiveVersionCode = archiveVersionCode,
        archiveSigners = archiveSigners,
        installedPackage = "io.github.brealorg.subshell",
        installedSigners = installedSigners,
        expectedVersionCode = 271,
        signersReadable = signersReadable,
    )

    @Test
    fun onlyThisAppAtTheNamedVersionByItsSignerIsInstalled() {
        assertTrue(matches())
        assertFalse("another signer", matches(archiveSigners = setOf("someone-else")))
        assertFalse("another app", matches(archivePackage = "com.example.other"))
        assertFalse("another version than the manifest named", matches(archiveVersionCode = 272L))
        assertFalse("no installed signer to compare", matches(installedSigners = emptySet()))
    }

    @Test
    fun beforeAndroid9AnUnreadSignerIsLeftToTheInstaller() {
        assertTrue(matches(archiveSigners = emptySet(), signersReadable = false))
        assertFalse(matches(archiveSigners = setOf("someone-else"), signersReadable = false))
    }
}
