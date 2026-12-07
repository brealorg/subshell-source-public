package io.github.brealorg.subshell.update

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * SECLEAD03_ONLY_THE_INSTALLERS_ANSWER_IS_TAKEN_V1 (security audit run 1, lead 3): the widget host
 * can reach UpdateInstallResultReceiver with Subshell's identity (Glance's template and trampoline).
 * An answer without the seal the commit's callback carries is not Android's installer's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecLead03InstallAnswerTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val elsewhere = Intent(Intent.ACTION_VIEW).setClassName("dummy.host", "dummy.host.Page")

    private fun question(session: Int?) = Intent()
        .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
        .putExtra(Intent.EXTRA_INTENT, elsewhere)
        .apply { if (session != null) putExtra(PackageInstaller.EXTRA_SESSION_ID, session) }

    private fun shownNotifications() = context.getSystemService(NotificationManager::class.java).activeNotifications

    @Test
    fun anUnsealedQuestionPostsNothingAndOpensNothing() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)

        UpdateInstallResultReceiver().onReceive(context, question(session = 12))
        UpdateInstallResultReceiver().onReceive(context, question(session = null))

        assertTrue(shownNotifications().isEmpty())
        assertNull(shadowOf(context).nextStartedActivity)
    }

    @Test
    fun aSealFitsOnlyItsOwnSession() {
        val sealedFor12 = question(session = 13).putExtra(UPDATE_INSTALL_SEAL_EXTRA, updateInstallSeal(context, 12))
        assertFalse(isUpdateInstallAnswer(context, sealedFor12))
        assertFalse(isUpdateInstallAnswer(context, question(session = null)))
        assertTrue(
            isUpdateInstallAnswer(context, question(session = 12).putExtra(UPDATE_INSTALL_SEAL_EXTRA, updateInstallSeal(context, 12))),
        )
    }
}
