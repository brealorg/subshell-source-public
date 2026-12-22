package io.github.brealorg.subshell.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.brealorg.subshell.R
import io.github.brealorg.subshell.ui.theme.LocalReduceMotion
import java.time.LocalDate
import java.time.Month
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

private const val LAST_CHRISTMAS_DAY = 27

/**
 * CHRISTMAS01_THE_DECORATIONS_COME_AND_GO_BY_THE_DATE_V1: 1 to 27 December, every year, by the
 * phone's own date. No setting (owner 2026-12-19).
 */
internal fun isChristmasTime(today: LocalDate): Boolean =
    today.month == Month.DECEMBER && today.dayOfMonth <= LAST_CHRISTMAS_DAY

/** CHRISTMAS02_SNOW_HAS_A_SWITCH_V1 (owner 2026-12-22): Settings › Appearance › Snow while refreshing. */
internal val LocalChristmasSnow = staticCompositionLocalOf { true }

internal const val CHRISTMAS_SNOW_TAG = "christmas-snow"

/** The phone's date; tests set it. */
internal val LocalToday = staticCompositionLocalOf<() -> LocalDate> { LocalDate::now }

/** Read again on every return to the app, so a process kept alive past the last day drops them. */
@Composable
internal fun christmasNow(): Boolean {
    val today = LocalToday.current
    var christmas by remember(today) { mutableStateOf(isChristmasTime(today())) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { christmas = isChristmasTime(today()) }
    return christmas
}

@Composable
internal fun subshellMarkDrawable(): Int =
    if (christmasNow()) R.drawable.ic_subshell_in_app_christmas else R.drawable.ic_subshell_in_app

@Composable
internal fun drawerTaglineRes(): Int =
    if (christmasNow()) R.string.christmas_greeting else R.string.drawer_tagline

/** One flake now: [x] and [y] as parts of the snow's width and height. */
internal data class Snowflake(val x: Float, val y: Float, val radiusDp: Float, val turn: Float, val alpha: Float)

private const val FLAKES = 22
private const val LONGEST_FALL_SECONDS = 2.8f

/** New flakes start for at least this long, so a refresh that answers at once still snows. */
internal const val SHORTEST_SNOW_SECONDS = 0.9f

/** A steady value in 0..1 for flake [index]: the same snow each time, without random state. */
private fun spread(index: Int, step: Float): Float = (index * step).let { it - floor(it) }

/**
 * The flakes in the air [seconds] after the refresh began. After [stoppedAt] (null while it still
 * refreshes) no new flake starts, and those in the air fall to the end.
 */
internal fun snowflakesAt(seconds: Float, stoppedAt: Float?): List<Snowflake> {
    val lastStart = stoppedAt?.coerceAtLeast(SHORTEST_SNOW_SECONDS) ?: Float.MAX_VALUE
    return (0 until FLAKES).mapNotNull { index ->
        val fall = 1.7f + (LONGEST_FALL_SECONDS - 1.7f) * spread(index, 0.754f)
        val since = seconds - SHORTEST_SNOW_SECONDS * spread(index, 0.569f)
        if (since < 0f) return@mapNotNull null
        val round = floor(since / fall)
        if (seconds - since + round * fall > lastStart) return@mapNotNull null
        val y = since / fall - round
        val sway = sin(since * 2f + index) * 0.015f
        Snowflake(
            x = spread(index + 1, 0.618f) + sway,
            y = y,
            radiusDp = 2f + 4f * spread(index, 0.382f),
            turn = since * 0.6f + index,
            alpha = minOf(y / 0.1f, (1f - y) / 0.35f, 1f),
        )
    }
}

internal fun snowHasEnded(seconds: Float, stoppedAt: Float?): Boolean =
    stoppedAt != null && seconds > stoppedAt.coerceAtLeast(SHORTEST_SNOW_SECONDS) + LONGEST_FALL_SECONDS

/**
 * CHRISTMAS01_SNOW_FALLS_WHILE_A_LIST_REFRESHES_V1: a few flakes over the top of the list, gone a
 * moment after the answer. None with Reduce motion; it takes no touches and says nothing aloud.
 */
@Composable
internal fun BoxScope.ChristmasSnow(refreshing: Boolean, topPadding: Dp) {
    if (!christmasNow() || LocalReduceMotion.current || !LocalChristmasSnow.current) return
    val stillRefreshing by rememberUpdatedState(refreshing)
    var snowing by remember { mutableStateOf(false) }
    var seconds by remember { mutableFloatStateOf(0f) }
    var stoppedAt by remember { mutableStateOf<Float?>(null) }
    if (refreshing && !snowing) snowing = true
    if (!snowing) return
    LaunchedEffect(Unit) {
        var last = withInfiniteAnimationFrameNanos { it }
        seconds = 0f
        stoppedAt = null
        while (!snowHasEnded(seconds, stoppedAt)) {
            withInfiniteAnimationFrameNanos { now ->
                // At most a tenth of a second per frame: a pause does not skip the snow.
                seconds += ((now - last) / 1e9f).coerceAtMost(0.1f)
                last = now
            }
            stoppedAt = if (stillRefreshing) null else stoppedAt ?: seconds
        }
        snowing = false
    }
    val colour = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color.White else Color(0xFF6FA3DC)
    Canvas(
        Modifier
            .align(Alignment.TopCenter)
            .padding(top = topPadding)
            .fillMaxWidth()
            .height(260.dp)
            .testTag(CHRISTMAS_SNOW_TAG),
    ) {
        snowflakesAt(seconds, stoppedAt).forEach { drawSnowflake(it, colour) }
    }
}

private fun DrawScope.drawSnowflake(flake: Snowflake, colour: Color) {
    val centre = Offset(flake.x * size.width, flake.y * size.height)
    val radius = flake.radiusDp.dp.toPx()
    if (flake.radiusDp < 3.2f) {
        drawCircle(colour, radius = radius * 0.7f, center = centre, alpha = flake.alpha)
        return
    }
    repeat(3) { arm ->
        val angle = flake.turn + arm * PI.toFloat() / 3f
        val tip = Offset(cos(angle) * radius, sin(angle) * radius)
        drawLine(colour, centre - tip, centre + tip, 1.4.dp.toPx(), StrokeCap.Round, alpha = flake.alpha)
    }
}
