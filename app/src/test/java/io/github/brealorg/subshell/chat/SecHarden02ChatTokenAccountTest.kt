package io.github.brealorg.subshell.chat

import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** SECHARDEN02_A_CACHED_CHAT_TOKEN_SERVES_ONLY_ITS_ACCOUNT_V1 (security audit run 1, h07). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecHarden02ChatTokenAccountTest {
    private fun jwt(payload: String): String {
        val encoded = Base64.encodeToString(
            payload.toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        return "header.$encoded.signature"
    }

    private fun cached(token: String) = RedditChatCachedWebToken(
        token = token,
        expiresAtEpochMs = 10_000_000L,
        redditSessionFingerprint = "fp",
    )

    @Test
    fun aTokenForAnotherAccountIsNotHandedOut() {
        val mine = cached(jwt("""{"sub":"t2_me"}"""))
        assertEquals("me", mine.subject)
        assertTrue(redditChatWebTokenCacheUsable(mine, "fp", 0L, expectedProviderAccountId = "me"))
        assertTrue(redditChatWebTokenCacheUsable(mine, "fp", 0L, expectedProviderAccountId = "t2_me"))
        assertFalse(redditChatWebTokenCacheUsable(mine, "fp", 0L, expectedProviderAccountId = "other"))
        assertTrue(redditChatWebTokenCacheUsable(mine, "fp", 0L))
    }

    @Test
    fun aTokenWhoseAccountCannotBeReadKeepsTheFingerprintRule() {
        val opaque = cached("not-a-jwt")
        assertEquals(null, opaque.subject)
        assertTrue(redditChatWebTokenCacheUsable(opaque, "fp", 0L, expectedProviderAccountId = "other"))
        assertFalse(redditChatWebTokenCacheUsable(opaque, "other-fp", 0L, expectedProviderAccountId = "other"))
    }
}
