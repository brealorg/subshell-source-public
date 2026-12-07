package io.github.brealorg.subshell.auth

import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SECLEAD04_THE_LOGIN_WINDOW_OPENS_ONLY_SUBSHELLS_OWN_SIGN_IN_V1 (security audit run 1, lead 4):
 * the widget host can start the RedReader login window with Subshell's identity. A launch
 * Subshell did not seal, or one naming any page but Reddit's authorization, loads nothing and
 * clears nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecLead04LoginWindowLaunchTest {
    private val host = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

    private fun open(intent: Intent): RedReaderCompatibilityLoginActivity =
        Robolectric.buildActivity(RedReaderCompatibilityLoginActivity::class.java, intent).setup().get()

    @Test
    fun aLaunchSubshellDidNotSealLoadsNothingAndKeepsTheSession() {
        CookieManager.getInstance().setCookie(REDDIT, "reddit_session=signed-in-account")
        val forged = Intent(host, RedReaderCompatibilityLoginActivity::class.java)
            .putExtra(URL_EXTRA, "https://example.invalid/login")
            .putExtra(FRESH_EXTRA, true)

        assertTrue(open(forged).isFinishing)
        assertEquals("reddit_session=signed-in-account", CookieManager.getInstance().getCookie(REDDIT))
    }

    @Test
    fun aSealedLaunchWithItsFlagChangedLoadsNothing() {
        CookieManager.getInstance().setCookie(REDDIT, "reddit_session=signed-in-account")
        val sealed = RedReaderCompatibilityLoginActivity.createIntent(host, AUTHORIZATION_URL, freshAccountSession = false)

        assertTrue(open(Intent(sealed).putExtra(FRESH_EXTRA, true)).isFinishing)
        assertEquals("reddit_session=signed-in-account", CookieManager.getInstance().getCookie(REDDIT))
    }

    @Test
    fun onlyRedditsAuthorizationPageOpens() {
        assertTrue(open(RedReaderCompatibilityLoginActivity.createIntent(host, "https://example.invalid/login")).isFinishing)
        assertFalse(open(RedReaderCompatibilityLoginActivity.createIntent(host, AUTHORIZATION_URL)).isFinishing)

        assertTrue(isRedditAuthorizationPage(Uri.parse("https://www.reddit.com/api/v1/authorize.compact?client_id=a")))
        assertFalse(isRedditAuthorizationPage(Uri.parse("https://www.reddit.com.example.invalid/api/v1/authorize")))
        assertFalse(isRedditAuthorizationPage(Uri.parse("https://www.reddit.com/login")))
        assertFalse(isRedditAuthorizationPage(Uri.parse("http://www.reddit.com/api/v1/authorize")))
    }

    private companion object {
        const val REDDIT = "https://www.reddit.com/"
        const val AUTHORIZATION_URL = "https://www.reddit.com/api/v1/authorize?client_id=harness&state=sealed"
        const val FRESH_EXTRA = "io.github.brealorg.subshell.auth.REDREADER_FRESH_ACCOUNT_SESSION"
        const val URL_EXTRA = "io.github.brealorg.subshell.auth.REDREADER_AUTHORIZATION_URL"
    }
}
