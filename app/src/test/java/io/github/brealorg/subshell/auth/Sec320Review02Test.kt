package io.github.brealorg.subshell.auth

import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.github.brealorg.subshell.MainActivity
import io.github.brealorg.subshell.data.auth.AuthCallbackFailureKind
import io.github.brealorg.subshell.data.auth.AuthCallbackResult
import io.github.brealorg.subshell.data.auth.OAuthProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * SEC320REVIEW02_A_LATE_ANSWER_RETURNS_TO_SUBSHELL_V1: Allow in a browser tab left from a
 * cancelled or earlier sign-in reached the callback, which finished without starting
 * anything, so the reader was left on the browser's dead page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Sec320Review02Test {
    @Test
    fun anAnswerNoSignInWaitsForBringsSubshellBack() {
        assertTrue(strayCallbackReturnsToSubshell(AuthCallbackResult.Rejected(AuthCallbackFailureKind.NO_PENDING_AUTHORIZATION)))
        assertTrue(strayCallbackReturnsToSubshell(AuthCallbackResult.Rejected(AuthCallbackFailureKind.STATE_MISMATCH)))

        assertFalse(strayCallbackReturnsToSubshell(null))
        assertFalse(strayCallbackReturnsToSubshell(AuthCallbackResult.Rejected(AuthCallbackFailureKind.REDIRECT_URI_MISMATCH)))
        assertFalse(
            "a real answer goes on as a result",
            strayCallbackReturnsToSubshell(AuthCallbackResult.Accepted(OAuthProvider.REDDIT, denied = false)),
        )
    }

    @Test
    fun subshellComesBackAsFromItsIconWithNothingHandedOn() {
        val intent = subshellResumeIntent(ApplicationProvider.getApplicationContext())

        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(Intent.ACTION_MAIN, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_LAUNCHER))
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
        assertNull(intent.extras)
        assertNull(intent.data)
    }
}
