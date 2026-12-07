package io.github.brealorg.subshell.auth

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SECHARDEN02 (security audit run 1, h06): the login window shows only sign-in pages. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecHarden02LoginWindowTest {
    // SECHARDEN02_ONLY_THE_SIGN_IN_HOSTS_LOAD_V1
    @Test
    fun pagesPeopleWriteOnGoogleAndAppleAreBlocked() {
        listOf(
            "https://sites.google.com/view/reddit-login",
            "https://docs.google.com/forms/d/e/x/viewform",
            "https://discussions.apple.com/thread/1",
            "https://www.apple.com/",
        ).forEach { url -> assertEquals(url, LoginNavigation.BLOCK, loginNavigationFor(Uri.parse(url))) }
        listOf(
            "https://accounts.google.de/accounts/SetSID",
            "https://account.apple.com/sign-in",
        ).forEach { url -> assertEquals(url, LoginNavigation.LOAD, loginNavigationFor(Uri.parse(url))) }
    }

    // SECHARDEN02_A_PAGE_OFF_THE_LIST_IS_STOPPED_AS_IT_STARTS_V1
    @Test
    fun aPostedPageOffTheListIsStoppedWhenItStarts() {
        assertTrue(loginPageStartIsBlocked(Uri.parse("https://example.com/collect")))
        assertTrue(loginPageStartIsBlocked(Uri.parse("http://www.reddit.com/login")))
        assertFalse(loginPageStartIsBlocked(Uri.parse("https://www.reddit.com/login")))
        assertFalse(loginPageStartIsBlocked(Uri.parse("about:blank")))
    }

    // SECHARDEN02_A_SIGN_IN_NOT_KEPT_LEAVES_NO_WEB_LOGIN_V1
    @Test
    fun onlyAnAcceptedOrInterruptedSignInKeepsTheWebLogin() {
        assertFalse(loginWindowResultDropsWebLogin("accepted"))
        assertFalse(loginWindowResultDropsWebLogin(RedReaderCompatibilityLoginActivity.INTERRUPTED_RESULT_TOKEN))
        listOf("cancelled", "denied", "rejected:STATE_MISMATCH", "missing_uri").forEach { token ->
            assertTrue(token, loginWindowResultDropsWebLogin(token))
        }
    }
}
