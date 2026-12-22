package io.github.brealorg.subshell.ui.screens

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import io.github.brealorg.subshell.ui.ViewerCloseAnimation
import io.github.brealorg.subshell.ui.ViewerMotionSpeed
import io.github.brealorg.subshell.ui.ViewerSwipeClose
import io.github.brealorg.subshell.ui.theme.LocalReduceMotion
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

// SWIPECLOSE01_A_SWIPE_DOWN_CLOSES_THE_MEDIA_VIEWER_V1 (owner 2026-12-21): pictures, GIFs, galleries,
// comment images and videos follow a finger and close on release.
// The gesture sits outside everything else, so the others get the movement first: a zoomed picture
// pans, a sideways swipe pages, and a video's timeline and landscape brightness/volume swipes stay.
//
// SWIPECLOSE02_THE_PICTURE_FLOATS_FREE_AND_CLOSES_UP_OR_DOWN_V1 (owner 2026-12-22, after the first
// form "felt wrong" next to Google Photos): the picture stays under the finger where it was taken
// (it shrinks around that point, sideways too), the black is gone after a quarter of the screen so
// the screen behind shows (ViewerBackdrop.kt), and a swipe up closes as well as one down (the
// owner's choice: no info panel for up). A touch still has to win as a vertical drag first, so a
// touch that starts sideways stays the gallery's page swipe.
//
// SWIPECLOSE02_THE_PICTURE_FLIES_BACK_TO_ITS_PLACE_V1: closing (a swipe, Back, the back arrow, the
// back gesture) flies the picture into the place it was opened from, cropped as it was drawn there,
// and opening flies it out of that place. Without a place it slides on in the swipe's direction and
// fades. Reduce motion keeps the old way: no following, no flight.

/** Dragged this far (up or down), a release closes. */
internal val SwipeDownToCloseDistance = 96.dp

/** A release at this speed (per second) decides by its direction, whatever the distance. */
internal val SwipeDownToCloseVelocity = 400.dp

/** The picture shrinks to this scale by [SwipeShrinkFraction] of the height. */
internal const val SwipeMinScale = 0.6f
internal const val SwipeShrinkFraction = 0.6f

/** The black is gone when the picture has been dragged this fraction of the height. */
internal const val SwipeScrimGoneFraction = 0.25f

// Material 3 motion tokens (owner 2026-12-22: 350/300 ms felt "a notch fast"): long1, medium4, medium1.
internal const val ViewerFlightInMillis = 450
internal const val ViewerFlightOutMillis = 400
internal const val ViewerSlideOutMillis = 250

private val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

/** SWIPECLOSE02_THE_VIEWER_MOTION_IS_THE_READERS_CHOICE_V1: the reader's three viewer motion settings. */
@androidx.compose.runtime.Immutable
internal data class ViewerMotionPrefs(
    val swipe: ViewerSwipeClose = ViewerSwipeClose.UP_AND_DOWN,
    val animation: ViewerCloseAnimation = ViewerCloseAnimation.FLY_TO_PLACE,
    val speed: ViewerMotionSpeed = ViewerMotionSpeed.NORMAL,
) {
    fun millis(base: Int): Int = (base * speed.factor).toInt()
}

internal val LocalViewerMotionPrefs = androidx.compose.runtime.staticCompositionLocalOf { ViewerMotionPrefs() }

@Stable
internal class SwipeDownToCloseState(entering: Boolean = false) {
    /** The finger's vertical travel; negative is up. */
    var offsetPx by mutableFloatStateOf(0f)

    /** The finger's sideways travel, followed only while a vertical drag runs. */
    var offsetXPx by mutableFloatStateOf(0f)
    var heightPx by mutableIntStateOf(0)
    var widthPx by mutableIntStateOf(0)
    internal var positionInWindow = Offset.Zero

    /** More than one finger is, or was, down in this touch: it is a pinch. Cleared when the last finger lifts. */
    var pinching by mutableStateOf(false)

    /** The same, kept until the next touch begins, for the release that ends this one. */
    internal var pinchedThisTouch = false

    /** The spring back after a short drag; a new drag stops it (review 2026-12-22). */
    internal var springBack: Job? = null

    /** A vertical drag has won the touch: the picture follows the finger, sideways too. */
    internal var dragging = false

    /** Where the finger went down, in the viewer: the picture shrinks around it. */
    internal var origin = Offset.Zero

    /** Waiting for its first size to fly in from where it was opened. */
    internal var entering = entering

    /** The flight in; a drag or a close stops it (review 2026-12-22: both wrote the picture at once). */
    internal var flyIn: Job? = null

    /** Flying away; further closes and drags are ignored. */
    internal var closing by mutableStateOf(false)

    // What is drawn: scale and translation about the centre, the clip (viewer coordinates; null is
    // none), the black's alpha and the picture's alpha.
    var scale by mutableFloatStateOf(1f)
    var translation by mutableStateOf(Offset.Zero)
    var clip by mutableStateOf<Rect?>(null)
    var scrim by mutableFloatStateOf(if (entering) 0f else 1f)
    var contentAlpha by mutableFloatStateOf(if (entering) 0f else 1f)

    /** True while the picture is away from its place (the chrome hides). */
    val moved: Boolean
        get() = closing || scale != 1f || translation != Offset.Zero || clip != null || scrim < 1f || contentAlpha < 1f

    /** How far the backdrop has faded, 0 to 1. */
    val progress: Float
        get() = 1f - scrim

    internal fun followFinger() {
        val height = heightPx.toFloat()
        if (height <= 0f) return
        val distance = abs(offsetPx)
        val shrink = (distance / (height * SwipeShrinkFraction)).coerceIn(0f, 1f)
        val k = 1f - (1f - SwipeMinScale) * shrink
        val centre = Offset(widthPx / 2f, height / 2f)
        scale = k
        // The point under the finger stays under it: scaling about [origin], then the finger's travel.
        translation = (origin - centre) * (1f - k) + Offset(offsetXPx, offsetPx)
        scrim = 1f - (distance / (height * SwipeScrimGoneFraction)).coerceIn(0f, 1f)
    }

    internal fun resetPlace() {
        offsetPx = 0f
        offsetXPx = 0f
        scale = 1f
        translation = Offset.Zero
        clip = null
        scrim = 1f
        contentAlpha = 1f
    }

    /** Takes over what the system back gesture drew (PredictiveMediaBack.kt), so a flight starts there. */
    internal fun adoptPredictiveBack(progress: Float, shiftPx: Float) {
        if (progress <= 0f) return
        scale *= 1f - (1f - PredictiveMediaBackMinScale) * progress
        translation += Offset(shiftPx * progress, 0f)
        scrim = min(scrim, 1f - (1f - PredictiveMediaBackMinBackdropAlpha) * progress)
    }

    internal suspend fun animateTo(
        scale: Float,
        translation: Offset,
        clip: Rect?,
        scrim: Float,
        contentAlpha: Float,
        millis: Int,
        easing: Easing,
    ) {
        val full = Rect(0f, 0f, widthPx.toFloat(), heightPx.toFloat())
        val fromScale = this.scale
        val fromTranslation = this.translation
        val unclipped = this.clip == null && clip == null
        val fromClip = this.clip ?: full
        val toClip = clip ?: full
        val fromScrim = this.scrim
        val fromAlpha = this.contentAlpha
        animate(0f, 1f, animationSpec = tween(millis, easing = easing)) { f, _ ->
            this.scale = lerp(fromScale, scale, f)
            this.translation = androidx.compose.ui.geometry.lerp(fromTranslation, translation, f)
            this.clip = if (unclipped || (clip == null && f >= 1f)) null else lerp(fromClip, toClip, f)
            this.scrim = lerp(fromScrim, scrim, f)
            this.contentAlpha = lerp(fromAlpha, contentAlpha, f)
        }
    }
}

/** Where the picture must be drawn to sit exactly where it was opened from, cropped as there. */
internal data class ViewerFlight(val scale: Float, val translation: Offset, val clip: Rect)

/**
 * [source] is in the viewer's coordinates; the picture is fitted in the [width]×[height] viewer at
 * [contentAspect] (or the source's own shape when unknown) and fills the source as a crop would.
 */
internal fun viewerFlightTo(source: Rect, width: Float, height: Float, contentAspect: Float?): ViewerFlight? {
    if (width <= 0f || height <= 0f || source.width <= 0f || source.height <= 0f) return null
    val aspect = contentAspect?.takeIf { it > 0f && it.isFinite() } ?: (source.width / source.height)
    val fitWidth = min(width, height * aspect)
    val fitHeight = fitWidth / aspect
    val scale = max(source.width / fitWidth, source.height / fitHeight)
    return ViewerFlight(scale, source.center - Offset(width / 2f, height / 2f), source)
}

@Composable
internal fun rememberSwipeDownToCloseState(): SwipeDownToCloseState {
    val backdrop = LocalViewerBackdrop.current
    val reduceMotion = LocalReduceMotion.current
    val prefs = LocalViewerMotionPrefs.current
    return remember {
        SwipeDownToCloseState(
            entering = !reduceMotion && prefs.animation == ViewerCloseAnimation.FLY_TO_PLACE &&
                backdrop?.picture != null && backdrop.sourceInWindow != null,
        )
    }
}

/**
 * Whether a release closes. [offsetPx] and [velocityPx] are vertical, negative upward. A fast release
 * back toward the start cancels; a fast one onward closes; otherwise the distance decides.
 */
internal fun verticalSwipeCloses(offsetPx: Float, velocityPx: Float, distancePx: Float, minVelocityPx: Float): Boolean {
    if (offsetPx == 0f) return false
    val onward = velocityPx * sign(offsetPx)
    return when {
        onward <= -minVelocityPx -> false
        onward >= minVelocityPx -> true
        else -> abs(offsetPx) >= distancePx
    }
}

/** Flies the picture back to where it was opened from (or slides it out), then closes. */
internal suspend fun SwipeDownToCloseState.flyAway(
    backdrop: ViewerBackdrop?,
    reduceMotion: Boolean,
    contentAspect: Float?,
    density: Density,
    onClose: () -> Unit,
    prefs: ViewerMotionPrefs = ViewerMotionPrefs(),
) {
    if (closing) return
    closing = true
    // SWIPECLOSE02_A_CLOSE_STOPS_THE_FLIGHT_IN_V1 (review 2026-12-22)
    flyIn?.cancel()
    try {
        if (!reduceMotion && prefs.animation != ViewerCloseAnimation.NONE && widthPx > 0 && heightPx > 0) {
            val source = backdrop?.takeIf { it.picture != null }?.sourceInWindow
                ?.takeIf { prefs.animation == ViewerCloseAnimation.FLY_TO_PLACE }
                ?.translate(-positionInWindow)
            val flight = source?.let { viewerFlightTo(it, widthPx.toFloat(), heightPx.toFloat(), contentAspect) }
            if (flight != null) {
                animateTo(
                    flight.scale, flight.translation, flight.clip, 0f, 1f,
                    prefs.millis(ViewerFlightOutMillis), FastOutSlowInEasing,
                )
            } else {
                val direction = if (offsetPx < 0f) -1f else 1f
                val slide = with(density) { 160.dp.toPx() } * direction
                animateTo(
                    scale * 0.9f, translation + Offset(0f, slide), null, 0f, 0f,
                    prefs.millis(ViewerSlideOutMillis), FastOutSlowInEasing,
                )
            }
        }
        onClose()
    } finally {
        closing = false
        resetPlace()
    }
}

/** Back, the back arrow and the back gesture close through this, so they fly as the swipe does. */
@Composable
internal fun rememberViewerClose(
    state: SwipeDownToCloseState,
    reduceMotion: Boolean,
    onClose: () -> Unit,
    contentAspect: Float? = null,
): () -> Unit {
    val backdrop = LocalViewerBackdrop.current
    val density = LocalDensity.current
    val prefs = LocalViewerMotionPrefs.current
    val scope = rememberCoroutineScope()
    return remember(state, reduceMotion, onClose, contentAspect, backdrop, density, scope, prefs) {
        {
            if (!state.closing) {
                scope.launch { state.flyAway(backdrop, reduceMotion, contentAspect, density, onClose, prefs) }
            }
        }
    }
}

@Composable
internal fun Modifier.swipeDownToClose(
    state: SwipeDownToCloseState,
    reduceMotion: Boolean,
    onClose: () -> Unit,
    enabled: Boolean = true,
    contentAspect: Float? = null,
): Modifier {
    val density = LocalDensity.current
    val backdrop = LocalViewerBackdrop.current
    val prefs = LocalViewerMotionPrefs.current
    // SWIPECLOSE02_THE_GESTURE_READS_THE_SETTINGS_OF_NOW_V1 (review 2026-12-22): the pointer loop
    // below starts once; it reads these, not what the first composition saw.
    val currentPrefs by rememberUpdatedState(prefs)
    val currentReduceMotion by rememberUpdatedState(reduceMotion)
    // Keyed on the state alone and waiting for the size inside: a key that changes, or a branch
    // left, would cancel the flight it started.
    LaunchedEffect(state) {
        if (!state.entering) return@LaunchedEffect
        snapshotFlow { state.widthPx > 0 && state.heightPx > 0 }.first { it }
        run {
            state.entering = false
            state.flyIn = coroutineContext[Job]
            val source = backdrop?.sourceInWindow?.translate(-state.positionInWindow)
            val flight = source?.let {
                viewerFlightTo(it, state.widthPx.toFloat(), state.heightPx.toFloat(), contentAspect)
            }
            if (flight == null) {
                state.resetPlace()
            } else {
                state.scale = flight.scale
                state.translation = flight.translation
                state.clip = flight.clip
                state.scrim = 0f
                state.contentAlpha = 1f
                try {
                    state.animateTo(1f, Offset.Zero, null, 1f, 1f, prefs.millis(ViewerFlightInMillis), EmphasizedDecelerate)
                } finally {
                    if (!state.closing && !state.dragging) state.resetPlace()
                }
            }
        }
    }
    return this
        .onPlaced { coordinates ->
            state.widthPx = coordinates.size.width
            state.heightPx = coordinates.size.height
            state.positionInWindow = coordinates.positionInWindow()
        }
        .pointerInput(state) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                state.pinching = false
                state.pinchedThisTouch = false
                state.origin = down.position
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.count { it.pressed } > 1) {
                        state.pinching = true
                        state.pinchedThisTouch = true
                    }
                    // SWIPECLOSE02: once the vertical drag has won, the picture is where the finger is.
                    // A deliberate exception to "prefer platform gesture primitives" (HANDOVER-HISTORY
                    // 2026-12-22): the draggable still decides that a vertical drag won (slop, pager,
                    // zoom, video gestures keep their order); only the picture's place is read from
                    // the finger itself, so the point taken stays under it, sideways too.
                    if (state.dragging && !state.pinching && !state.closing) {
                        event.changes.firstOrNull { it.id == down.id && it.pressed }?.let { change ->
                            val travel = change.position.y - down.position.y
                            // SWIPECLOSE02_DOWN_ONLY_DOES_NOT_FOLLOW_UPWARD_V1 (review 2026-12-22): above
                            // the start the picture stays put, sideways too, as SWIPECLOSE01 did.
                            if (currentPrefs.swipe == ViewerSwipeClose.DOWN_ONLY && travel <= 0f) {
                                state.offsetPx = 0f
                                state.offsetXPx = 0f
                            } else {
                                state.offsetPx = travel
                                state.offsetXPx = change.position.x - down.position.x
                            }
                            if (!currentReduceMotion) state.followFinger()
                        }
                    }
                } while (event.changes.any { it.pressed })
                // SWIPECLOSE01_A_PINCH_DOES_NOT_DISABLE_THE_NEXT_SWIPE_V1 (review 2026-12-22): cleared
                // when the last finger lifts, so the draggable is on again before the next touch; at
                // that touch's down it was still off, and the first swipe after a pinch did nothing.
                state.pinching = false
            }
        }
        .draggable(
            // The finger's place is read above; the draggable decides only that a vertical drag won.
            state = rememberDraggableState { },
            orientation = Orientation.Vertical,
            enabled = enabled && prefs.swipe != ViewerSwipeClose.OFF && !state.pinching && !state.closing,
            onDragStarted = {
                state.springBack?.cancel()
                // SWIPECLOSE02_A_DRAG_STOPS_THE_FLIGHT_IN_V1 (review 2026-12-22): the finger has it now,
                // whole and uncropped.
                state.flyIn?.cancel()
                state.clip = null
                state.contentAlpha = 1f
                state.entering = false
                state.dragging = true
            },
            onDragStopped = { velocity ->
                state.dragging = false
                val closes = !state.pinchedThisTouch && with(density) {
                    verticalSwipeCloses(
                        state.offsetPx,
                        velocity,
                        SwipeDownToCloseDistance.toPx(),
                        SwipeDownToCloseVelocity.toPx(),
                    )
                }
                if (closes) {
                    state.flyAway(backdrop, reduceMotion, contentAspect, density, onClose, prefs)
                } else if (reduceMotion) {
                    state.resetPlace()
                } else {
                    // SWIPECLOSE01_A_NEW_DRAG_STOPS_THE_SPRING_BACK_V1 (review 2026-12-22)
                    state.springBack = currentCoroutineContext()[Job]
                    state.offsetPx = 0f
                    state.offsetXPx = 0f
                    state.animateTo(1f, Offset.Zero, null, 1f, 1f, prefs.millis(ViewerFlightOutMillis), FastOutSlowInEasing)
                }
            },
        )
        .drawWithContent {
            val clip = state.clip
            if (clip == null) {
                drawContent()
            } else {
                clipRect(clip.left, clip.top, clip.right, clip.bottom) { this@drawWithContent.drawContent() }
            }
        }
        .graphicsLayer {
            scaleX = state.scale
            scaleY = state.scale
            translationX = state.translation.x
            translationY = state.translation.y
            alpha = state.contentAlpha
        }
}
