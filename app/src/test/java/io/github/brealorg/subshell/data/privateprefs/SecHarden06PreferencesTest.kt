package io.github.brealorg.subshell.data.privateprefs

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.data.cache.CachePayloadSeal
import io.github.brealorg.subshell.data.cache.CipherCachePayloadSeal
import io.github.brealorg.subshell.data.cache.SoftwareAesCipher
import io.github.brealorg.subshell.ui.hiddenCommunityNamesPreferenceKey
import io.github.brealorg.subshell.ui.userTagsPreferenceKey
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SECHARDEN06_A_PLAIN_PREFERENCE_IS_REFUSED_AFTER_THE_SWEEP_V1: a plain value under a sealed key was
 * read as it is (an older build's value, sealed by the sweep), so a plain value written into the
 * file could stand in for a sealed one. Once a file's sweep has sealed everything a marker records
 * it (with the file's sealed-key rules), and from then on such a value reads as missing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecHarden06PreferencesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val raw: SharedPreferences = context.getSharedPreferences("secharden06", Context.MODE_PRIVATE)
    private val account = "reddit:me"
    private val hiddenKey = hiddenCommunityNamesPreferenceKey(account)
    private val notesKey = userTagsPreferenceKey(account)
    private val marker by lazy { File(File(folder.root, "swept"), "secharden06") }
    private val rules = "v1\nrules of this test\n"
    private val savedProduction = CachePayloadSeal.production

    @Before
    fun clean() {
        raw.edit().clear().commit()
    }

    @After
    fun restoreSeal() {
        CachePayloadSeal.production = savedProduction
    }

    private fun prefs(failToSeal: Boolean = false, markerRules: String = rules) = SealedKeysPreferences(
        raw,
        { CipherCachePayloadSeal(SoftwareAesCipher(keyByte = 1, failToSeal = failToSeal)) },
        sweepMarker = SealedKeysPreferences.SweepMarker({ marker }, markerRules),
    )

    /** What an older build left, or what someone writing into the file puts there: plain values. */
    private fun writePlain() {
        raw.edit()
            .putString(hiddenKey, "r/secret")
            .putStringSet(notesKey, mutableSetOf("u/someone=note"))
            .putString("plain_setting", "kept")
            .commit()
    }

    @Test
    fun beforeTheSweepHasFinishedAPlainValueIsReadAsBefore() {
        writePlain()
        val prefs = prefs()

        assertEquals("r/secret", prefs.getString(hiddenKey, null))
        assertEquals(setOf("u/someone=note"), prefs.getStringSet(notesKey, null))
        assertFalse(marker.exists())
    }

    @Test
    fun afterAFinishedSweepAPlainValueUnderASealedKeyReadsAsMissing() {
        writePlain()
        val prefs = prefs()

        assertEquals(2, prefs.sealLegacyValues())
        assertEquals("the marker names the rules it was written under", rules, marker.readText())
        assertEquals("r/secret", prefs.getString(hiddenKey, null))

        writePlain()

        assertNull(prefs.getString(hiddenKey, null))
        assertNull(prefs.getStringSet(notesKey, null))
        assertFalse(prefs.all.containsKey(hiddenKey))
        assertFalse(prefs.all.containsKey(notesKey))
        // A key that is not sealed is plain on purpose.
        assertEquals("kept", prefs.getString("plain_setting", null))
        // A sealed write over it works and reads back.
        prefs.edit().putString(hiddenKey, "r/new").commit()
        assertEquals("r/new", prefs.getString(hiddenKey, null))
    }

    @Test
    fun aNewInstanceFindsTheMarkerAndRefusesAtOnce() {
        prefs().sealLegacyValues()
        assertTrue(marker.isFile)
        writePlain()

        assertNull(prefs().getString(hiddenKey, null))
    }

    @Test
    fun aValueTheSealCouldNotSealKeepsTheMarkerAwayAndStaysReadable() {
        writePlain()
        val prefs = prefs(failToSeal = true)

        prefs.sealLegacyValues()

        assertFalse(marker.exists())
        assertEquals("r/secret", prefs.getString(hiddenKey, null))
    }

    @Test
    fun aMarkerWrittenUnderOtherRulesDoesNotCount() {
        prefs(markerRules = "v1\nolder rules\n").sealLegacyValues()
        writePlain()

        val prefs = prefs()
        assertEquals("a key sealed since the marker keeps its older plain value", "r/secret", prefs.getString(hiddenKey, null))

        prefs.sealLegacyValues()
        assertEquals(rules, marker.readText())
        writePlain()
        assertNull(prefs.getString(hiddenKey, null))
    }

    @Test
    fun theAppsFilesKeepTheirMarkersInTheNoBackupFolder() {
        CachePayloadSeal.production = { CipherCachePayloadSeal(SoftwareAesCipher(keyByte = 1)) }
        val name = SealedKeysPreferences.SETTINGS_PREFERENCES_NAME
        val settings = SealedKeysPreferences.instance(context, name)

        settings.sealLegacyValues()

        val written = File(File(context.noBackupFilesDir, SealedKeysPreferences.SWEEP_MARKER_DIRECTORY), name)
        assertEquals(SealedKeysPreferences.sweepRulesOf(name), written.readText())
        assertTrue(written.readText().contains("hidden_community_names:"))
    }
}
