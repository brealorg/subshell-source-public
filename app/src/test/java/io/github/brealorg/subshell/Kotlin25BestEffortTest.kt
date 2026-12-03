package io.github.brealorg.subshell

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * KOTLIN25_A_BEST_EFFORT_STEP_STILL_CANCELS_V1 (Kotlin 2.5 update, 2026-12-02): a best-effort
 * step drops its failure like the bare runCatching it replaced, but a cancellation cancels.
 */
class Kotlin25BestEffortTest {
    @Test
    fun aFailureIsDroppedAndTheNextStepRuns() {
        val steps = mutableListOf<String>()
        bestEffort { error("disk full") }
        bestEffort { throw StackOverflowError() }
        bestEffort { steps += "after" }
        assertEquals(listOf("after"), steps)
    }

    @Test
    fun aCancelledCoroutineIsNotKeptRunningByABestEffortStep() = runBlocking {
        var reachedAfterTheStep = false
        val job = async(start = CoroutineStart.UNDISPATCHED) {
            bestEffort { delay(60_000) }
            reachedAfterTheStep = true
        }
        yield()
        job.cancel()
        val outcome = runCatching { job.await() }.exceptionOrNull()
        assertTrue(outcome is CancellationException)
        assertTrue("the step after a cancelled best-effort step did not run", !reachedAfterTheStep)
    }
}
