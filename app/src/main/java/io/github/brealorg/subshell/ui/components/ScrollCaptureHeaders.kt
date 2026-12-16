package io.github.brealorg.subshell.ui.components

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalScrollCaptureInProgress

/**
 * SCROLLCAPTURE01_A_LONG_SCREENSHOT_HAS_NO_PINNED_HEADER_V1: Android's long screenshot
 * scrolls the list piece by piece and joins the pieces. A sticky header stays pinned at
 * the top of every piece, so the joined picture showed it again over the rows (and a row
 * twice). While a long screenshot is taken ([LocalScrollCaptureInProgress], Compose's own
 * signal for this) the header is an ordinary row under the same key and scrolls with the
 * content; otherwise it pins as before.
 */
internal fun LazyListScope.stickyHeaderOutsideCapture(
    capturing: Boolean,
    key: Any,
    content: @Composable LazyItemScope.() -> Unit,
) {
    if (capturing) {
        item(key = key) { content() }
    } else {
        stickyHeader(key = key) { content() }
    }
}

/**
 * Test seam: Compose's own provider for [LocalScrollCaptureInProgress] is internal, so a
 * test says "a long screenshot is being taken" here. Null means ask Compose.
 */
internal val LocalScrollCaptureOverride = staticCompositionLocalOf<Boolean?> { null }

/** True while Android takes a long screenshot of this window. */
internal val scrollCaptureInProgress: Boolean
    @Composable
    @ReadOnlyComposable
    get() = LocalScrollCaptureOverride.current ?: LocalScrollCaptureInProgress.current
