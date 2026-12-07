package io.github.brealorg.subshell.update

import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.brealorg.subshell.BuildConfig
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * SECHARDEN04REVIEW01_AN_ARCHIVE_IS_READ_WITH_BOTH_SIGNATURE_FLAGS_V1: the signer check reads a real
 * APK on a real Android. The app's own installed APK stands in for a downloaded update: same
 * package, same signer, its own version code. On Android 9 an archive's signingInfo was missing
 * with GET_SIGNING_CERTIFICATES alone, so every update there was refused.
 */
@RunWith(AndroidJUnit4::class)
class SecHarden04UpdateSignerInstrumentedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun ownApkCopy(): File {
        val copy = File(context.cacheDir, "secharden04-own.apk")
        File(context.applicationInfo.sourceDir).copyTo(copy, overwrite = true)
        return copy
    }

    @Test
    fun theInstalledAppsOwnApkPassesAndAnotherVersionDoesNot() {
        val apk = ownApkCopy()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val oneFlag = context.packageManager.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
                Log.i("SecHarden04", "sdk=${Build.VERSION.SDK_INT} signingInfo_with_one_flag=${oneFlag?.signingInfo != null}")
            }
            assertTrue(updateApkIsThisAppsNext(context, apk, BuildConfig.VERSION_CODE))
            assertFalse(updateApkIsThisAppsNext(context, apk, BuildConfig.VERSION_CODE + 1))
        } finally {
            apk.delete()
        }
    }
}
