package io.github.brealorg.subshell.data.auth

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.harness.FakeAndroidKeyStore
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SECHARDEN06_AN_UNBOUND_AUTH_FILE_IS_REFUSED_AFTER_THE_SWEEP_V1: a version 1 auth envelope (no place
 * bound into it, SECAUDIT28) was still read, so a version 1 file put into a place could stand in for
 * that place's own file. A one-time sweep binds every stored auth file and records it; after that a
 * version 1 envelope is refused. The sweep never deletes; a file it cannot read keeps the marker away.
 * The cipher is the app's real AES-GCM envelope over the test key store.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecHarden06AuthFilesTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val authDirectory = File(context.noBackupFilesDir, EncryptedAuthSessionStore.AUTH_DIRECTORY_NAME)
    private val configurationDirectory =
        File(context.noBackupFilesDir, EncryptedAuthSessionStore.AUTH_CONFIGURATION_DIRECTORY_NAME)
    private val marker = File(File(context.noBackupFilesDir, "auth-state"), EncryptedAuthSessionStore.BIND_MARKER_FILE)
    private val cipher = AndroidKeystoreAesGcmCipher()

    @Before
    fun installKeyStore() {
        FakeAndroidKeyStore.install()
        EncryptedAuthSessionStore.resetKeyCheckForTests(context)
        marker.delete()
    }

    @After
    fun uninstallKeyStore() {
        EncryptedAuthSessionStore(context).clearAll()
        configurationDirectory.deleteRecursively()
        EncryptedAuthSessionStore.resetKeyCheckForTests(context)
        marker.delete()
        FakeAndroidKeyStore.uninstall()
    }

    private fun session(account: String) = StoredOAuthSession(
        provider = OAuthProvider.REDDIT,
        tokens = OAuthTokenSet("access-$account", "refresh-$account", "bearer", "read identity", Long.MAX_VALUE),
        identity = AuthAccountIdentity(providerAccountId = "t2_$account", username = account),
        clientMode = OAuthClientMode.REDREADER_COMPATIBILITY,
        clientIdFingerprint = "fingerprint",
    )

    private fun legacyEnvelope(json: String): ByteArray = cipher.encrypt(json.toByteArray(Charsets.UTF_8))

    private fun version(file: File): Int = file.readBytes()[ENVELOPE_VERSION_INDEX].toInt()

    private fun registryFile() = File(authDirectory, "accounts.v1")

    private fun sessionFile(): File = authDirectory.listFiles().orEmpty().single { it.name.startsWith("session.v2.") }

    /** Two files written before the binding (version 1) beside one written after (version 2). */
    private fun writeMixedFiles(store: EncryptedAuthSessionStore) {
        store.saveSession("reddit:a", session("a"))
        store.saveAccountRegistry(StoredAuthAccountRegistry(accounts = emptyList(), activeAccountId = "local"))
        registryFile().writeBytes(legacyEnvelope("""{"accounts":[],"activeAccountId":"legacy"}"""))
        configurationDirectory.mkdirs()
        File(configurationDirectory, "reddit-oauth-client.v1").writeBytes(legacyEnvelope("{}"))
    }

    // SECHARDEN06REVIEW01_ONE_BIND_TRY_PER_PROCESS_V1: each call stands for a new process.
    private fun settleAndBind() {
        EncryptedAuthSessionStore.resetBindTryForTest()
        EncryptedAuthSessionStore.discardFilesFromAnotherKey(context, cipher)
        EncryptedAuthSessionStore.bindEveryFileOnce(context, cipher)
    }

    @Test
    fun beforeTheSweepAVersionOneFileIsReadAsBefore() {
        val store = EncryptedAuthSessionStore(context)
        writeMixedFiles(store)

        assertFalse(marker.exists())
        assertEquals("legacy", store.accountRegistry()?.activeAccountId)
    }

    @Test
    fun theSweepBindsEveryFileThenAVersionOneFileIsRefusedAndKept() {
        val store = EncryptedAuthSessionStore(context)
        writeMixedFiles(store)

        settleAndBind()

        assertTrue("every file bound is recorded", marker.isFile)
        assertEquals(2, version(registryFile()))
        assertEquals(2, version(File(configurationDirectory, "reddit-oauth-client.v1")))
        assertEquals("legacy", store.accountRegistry()?.activeAccountId)
        assertEquals("a", store.session("reddit:a")?.identity?.username)

        // A version 1 file put into an account's place.
        val forged = legacyEnvelope(
            kotlinx.serialization.json.Json.encodeToString(StoredOAuthSession.serializer(), session("b")),
        )
        sessionFile().writeBytes(forged)
        val read = runCatching { EncryptedAuthSessionStore(context).session("reddit:a") }

        assertTrue("refused: $read", read.isFailure)
        assertTrue(read.exceptionOrNull() is IllegalArgumentException)
        assertArrayEquals("the refused file is left as it is", forged, sessionFile().readBytes())
    }

    @Test
    fun aFileTheSweepCannotReadStaysAsItIsAndKeepsTheMarkerAway() {
        val store = EncryptedAuthSessionStore(context)
        writeMixedFiles(store)
        val damaged = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
        File(authDirectory, "pending.v1").writeBytes(damaged)

        settleAndBind()

        assertFalse(marker.exists())
        assertArrayEquals(damaged, File(authDirectory, "pending.v1").readBytes())
        // The readable version 1 files were bound all the same, and still read.
        assertEquals(2, version(registryFile()))
        assertEquals("legacy", store.accountRegistry()?.activeAccountId)
        registryFile().writeBytes(legacyEnvelope("""{"accounts":[],"activeAccountId":"legacy"}"""))
        assertEquals("without the marker a version 1 file still reads", "legacy", store.accountRegistry()?.activeAccountId)
    }

    @Test
    fun theSweepWaitsForTheKeyCheck() {
        val store = EncryptedAuthSessionStore(context)
        writeMixedFiles(store)

        EncryptedAuthSessionStore.bindEveryFileOnce(context, cipher)

        assertFalse(marker.exists())
        assertEquals(1, version(registryFile()))
    }

    @Test
    fun noFilesAtAllIsEveryFileBound() {
        settleAndBind()

        assertTrue(marker.isFile)
    }

    private companion object {
        const val ENVELOPE_VERSION_INDEX = 7 // after the 7-byte "SUBAUTH" magic
    }

    @Test
    fun anUnreadableFileIsTriedOncePerProcess() {
        val store = EncryptedAuthSessionStore(context)
        writeMixedFiles(store)
        File(authDirectory, "pending.v1").writeBytes(byteArrayOf(1, 2, 3))
        settleAndBind()
        assertFalse(marker.exists())
        registryFile().writeBytes(legacyEnvelope("""{"accounts":[],"activeAccountId":"legacy"}"""))

        // The same process does not read every file again.
        EncryptedAuthSessionStore.bindEveryFileOnce(context, cipher)
        assertEquals(1, version(registryFile()))
    }
}
