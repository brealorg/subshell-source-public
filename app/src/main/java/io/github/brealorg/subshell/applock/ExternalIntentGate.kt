package io.github.brealorg.subshell.applock

/**
 * SEC320_NOTHING_FROM_OUTSIDE_RUNS_UNDER_THE_LOCK_V1 (#320 adb run, L1/L2): a link, share,
 * shortcut or notification tap that arrived while the app lock was on was acted on behind the
 * overlay: the screen changed underneath and a search went to Reddit before the reader unlocked.
 * What comes from outside is now held, in order, until the app is ready, started and unlocked.
 */
//
// SEC320REVIEW01_WHAT_WAITS_UNDER_THE_LOCK_SURVIVES_A_RECREATION_V1 (review of #320, 2026-12-01):
// the gate lives in PendingLaunchViewModel, so what waits outlives a night-mode, language or
// font-size recreation; the activity hands over who delivers at each call (no activity kept).
internal class ExternalIntentGate<T> {
    private val held = ArrayDeque<T>()

    val holding: Int get() = held.size

    fun holds(predicate: (T) -> Boolean): Boolean = held.any(predicate)

    /** Takes [item] and delivers everything held at once when [mayRun]. */
    fun offer(item: T, mayRun: Boolean, deliver: (T) -> Unit) {
        held.addLast(item)
        release(mayRun, deliver)
    }

    /** Delivers everything held, oldest first, when [mayRun]; an item that arrives meanwhile waits its turn. */
    fun release(mayRun: Boolean, deliver: (T) -> Unit) {
        if (!mayRun) return
        while (held.isNotEmpty()) deliver(held.removeFirst())
    }
}

/** When something from outside may run: the runtime is ready, the activity started, the lock off. */
internal fun externalIntentsMayRun(runtimeReady: Boolean, started: Boolean, locked: Boolean): Boolean =
    runtimeReady && started && !locked
