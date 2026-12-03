package io.github.brealorg.subshell

import kotlin.coroutines.cancellation.CancellationException

/**
 * KOTLIN25_A_BEST_EFFORT_STEP_STILL_CANCELS_V1: runs a step whose failure changes nothing
 * the caller does next (a clean-up, a notification, a marker file). A failure is dropped,
 * as a bare `runCatching { }` did, but a [CancellationException] is rethrown, never folded
 * into the dropped failure. Kotlin 2.5 flags an unused `runCatching` result; almost every
 * one in the app was this.
 */
internal inline fun <T> bestEffort(block: () -> T) {
    try {
        val _ = block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
    }
}
