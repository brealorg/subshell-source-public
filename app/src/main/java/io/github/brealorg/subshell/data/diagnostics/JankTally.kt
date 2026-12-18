package io.github.brealorg.subshell.data.diagnostics

/**
 * ISSUE248_JANK_SUMMARY_PER_FOREGROUND_SESSION_V1 (#248): counts the frames
 * JankStats reports while the app is in front, per screen type (a route
 * token, never content), and hands one summary per foreground session to the
 * diagnostics log. Fed on the main thread by JankStats' listener; drained in
 * onStop.
 */
internal class JankTally {
    private var frames = 0
    private var jankFrames = 0
    private var worstFrameNanos = 0L
    private var worstFrameScreen: String? = null
    private var worstFrameAtStart = false
    private val jankByScreen = linkedMapOf<String, Int>()

    /**
     * [screen] is JankStats' frame state; [fallbackScreen] the last screen the app said was in
     * front (DIAGDETAIL01_THE_WORST_FRAME_SAYS_WHERE_V1: a third of the slow frames in a two-week
     * report had no state and read "unknown"). [atStart]: the frame came in the first seconds
     * after the process started.
     */
    fun add(
        durationNanos: Long,
        isJank: Boolean,
        screen: String?,
        fallbackScreen: String? = null,
        atStart: Boolean = false,
    ) {
        frames += 1
        if (!isJank) return
        jankFrames += 1
        val token = screen?.takeIf { it.matches(SCREEN_TOKEN) }
            ?: fallbackScreen?.takeIf { it.matches(SCREEN_TOKEN) }
            ?: UNKNOWN_SCREEN
        if (durationNanos > worstFrameNanos) {
            worstFrameNanos = durationNanos
            worstFrameScreen = token
            worstFrameAtStart = atStart
        }
        jankByScreen[token] = (jankByScreen[token] ?: 0) + 1
    }

    /**
     * The session's summary, or null when nothing a reader could feel happened; resets
     * the tally. DIAGNOISE01_ONLY_JANK_A_READER_FEELS_IS_LOGGED_V1: a session is logged
     * when at least 1 % of its frames were slow or one frame froze (700 ms, Android
     * vitals' frozen frame). One slow frame in thousands wrote a line every time the
     * app left the front (85 of 144 lines in a two-week report, the worst 139 ms).
     */
    fun drain(): JankSummary? {
        val felt = jankFrames > 0 && (
            jankFrames.toLong() * 100 >= frames.toLong() * SLOW_FRAME_PERCENT ||
                worstFrameNanos >= FROZEN_FRAME_NANOS
            )
        val summary = if (!felt) {
            null
        } else {
            JankSummary(
                frames = frames,
                jankFrames = jankFrames,
                worstFrameMs = worstFrameNanos / 1_000_000,
                worstScreen = jankByScreen.maxByOrNull { (_, count) -> count }?.key ?: UNKNOWN_SCREEN,
                worstFrameScreen = worstFrameScreen,
                worstFrameAtStart = worstFrameAtStart,
            )
        }
        frames = 0
        jankFrames = 0
        worstFrameNanos = 0L
        worstFrameScreen = null
        worstFrameAtStart = false
        jankByScreen.clear()
        return summary
    }

    private companion object {
        val SCREEN_TOKEN = Regex("[a-z0-9_]{1,64}")
        const val UNKNOWN_SCREEN = "unknown"
        const val SLOW_FRAME_PERCENT = 1
        const val FROZEN_FRAME_NANOS = 700_000_000L
    }
}

internal data class JankSummary(
    val frames: Int,
    val jankFrames: Int,
    val worstFrameMs: Long,
    /** The screen type with the most slow frames. */
    val worstScreen: String,
    /** DIAGDETAIL01_THE_WORST_FRAME_SAYS_WHERE_V1 */
    val worstFrameScreen: String? = null,
    val worstFrameAtStart: Boolean? = null,
)
