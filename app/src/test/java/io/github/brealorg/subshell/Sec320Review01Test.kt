package io.github.brealorg.subshell

import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.os.Bundle
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.applock.AppLockSettings
import io.github.brealorg.subshell.applock.AppLockSettingsStore
import io.github.brealorg.subshell.applock.AppLockViewModel
import io.github.brealorg.subshell.auth.AuthRuntimePreparation
import io.github.brealorg.subshell.harness.ensureWorkManagerInitialized
import io.github.brealorg.subshell.inbox.conversationShortcutId
import io.github.brealorg.subshell.shortcuts.ConversationShortcutForwarders
import io.github.brealorg.subshell.shortcuts.LAUNCHER_SHORTCUT_ACTION
import io.github.brealorg.subshell.shortcuts.LAUNCHER_SHORTCUT_KIND_EXTRA
import io.github.brealorg.subshell.shortcuts.LauncherShortcutLaunchActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager
import org.robolectric.shadows.ShadowLooper

/** SEC320REVIEW01_* (review of the #320 fixes, 2026-12-01). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class Sec320Review01Test {
    private val application = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        ensureWorkManagerInitialized(application)
        AuthRuntimePreparation.clearForTests()
        runBlocking { runCatching { AuthRuntimePreparation.prepare(application).await() } }
        AppLockSettingsStore.write(application, AppLockSettings(enabled = true, delayMinutes = 0))
        shadowOf(application.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        Shadow.extract<ShadowBiometricManager>(application.getSystemService(BiometricManager::class.java)).apply {
            setCanAuthenticate(true)
            setAuthenticatorType(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
        }
    }

    @After
    fun tearDown() {
        AuthRuntimePreparation.clearForTests()
        AppLockSettingsStore.write(application, AppLockSettings(enabled = false, delayMinutes = 0))
    }

    private fun shortcutIntent() = Intent(application, MainActivity::class.java)
        .setAction(LAUNCHER_SHORTCUT_ACTION)
        .putExtra(LAUNCHER_SHORTCUT_KIND_EXTRA, "inbox")

    // SEC320REVIEW01_WHAT_WAITS_UNDER_THE_LOCK_SURVIVES_A_RECREATION_V1
    @Test
    fun aTapHeldUnderTheLockSurvivesARecreation() {
        val launch = shortcutIntent()
        val controller = Robolectric.buildActivity(MainActivity::class.java, launch).setup()
        ShadowLooper.idleMainLooper()
        assertEquals("held while locked", "inbox", launch.getStringExtra(LAUNCHER_SHORTCUT_KIND_EXTRA))

        controller.recreate()
        ShadowLooper.idleMainLooper()
        val activity = controller.get()
        ViewModelProvider(activity)[AppLockViewModel::class.java].controller(activity).unlock()
        ShadowLooper.idleMainLooper()

        assertNull("handled after the unlock", launch.getStringExtra(LAUNCHER_SHORTCUT_KIND_EXTRA))
        controller.destroy()
    }

    // SEC320REVIEW01_A_LAUNCH_HELD_UNDER_THE_LOCK_IS_NOT_HANDLED_V1
    @Test
    fun aLaunchStillHeldWhenTheProcessDiedIsOfferedAgain() {
        val launch = shortcutIntent()
        val saved = Bundle().apply { putBoolean("subshell_launch_intent_held", true) }
        val controller = Robolectric.buildActivity(MainActivity::class.java, launch).setup(saved)
        ShadowLooper.idleMainLooper()
        assertEquals("held while locked", "inbox", launch.getStringExtra(LAUNCHER_SHORTCUT_KIND_EXTRA))

        val activity = controller.get()
        ViewModelProvider(activity)[AppLockViewModel::class.java].controller(activity).unlock()
        ShadowLooper.idleMainLooper()

        assertNull("handled after the unlock", launch.getStringExtra(LAUNCHER_SHORTCUT_KIND_EXTRA))
        controller.destroy()
    }

    // SEC320REVIEW01_OLDER_CONVERSATION_SHORTCUTS_ARE_PUBLISHED_AGAIN_V1
    @Test
    fun anOlderConversationShortcutIsPublishedThroughTheForwarder() {
        val account = "reddit:redreader_compatibility:writer"
        val id = conversationShortcutId(account, "Someone")
        val older = ShortcutInfoCompat.Builder(application, id)
            .setShortLabel("Someone")
            .setIntent(Intent(Intent.ACTION_VIEW).setClass(application, MainActivity::class.java))
            .build()

        ConversationShortcutForwarders.runOnce(application) { listOf(older) }

        val published = ShortcutManagerCompat.getDynamicShortcuts(application).single { it.id == id }
        assertEquals(LauncherShortcutLaunchActivity::class.java.name, published.intent.component?.className)
        assertEquals("Someone", published.shortLabel.toString())
    }
}
