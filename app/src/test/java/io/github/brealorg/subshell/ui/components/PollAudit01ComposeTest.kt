package io.github.brealorg.subshell.ui.components

import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** POLLAUDIT01_A_POLL_END_IS_A_REAL_DATE_V1: a stored count too big for a number is shown as stored. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PollAudit01ComposeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aHugeStoredDayCountDoesNotCrash() {
        var shown: String? = null
        compose.setContent { shown = pollTimingShown("99999999999999d left") }
        compose.waitForIdle()
        assertEquals("99999999999999d left", shown)
    }
}
