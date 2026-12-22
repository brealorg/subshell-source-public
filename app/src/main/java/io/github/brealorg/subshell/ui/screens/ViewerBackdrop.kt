package io.github.brealorg.subshell.ui.screens

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

// SWIPECLOSE02_THE_SCREEN_BEHIND_SHOWS_THROUGH_V1 (owner 2026-12-22, "lean on Google"): as in Google
// Photos, the screen a viewer was opened from shows through while the viewer is dragged, and the
// picture flies out of its place there and back into it. Only one route is ever composed
// (ISSUE27_PREDICTIVE_ROUTE_BACK_V1: two would put two video owners on screen), so the screen behind
// is a still picture of the app, taken the moment a viewer opens, before the route changes, together
// with where the media sat on it ([viewerSource]). A video playing there shows as it was drawn then.
// Both are dropped when the viewer closes or the app changes size. Without them the viewer opens
// and closes over black, as before.

/** Where a viewer's media came from, by viewer: posts by id, comment pictures by address. */
internal fun postViewerSourceKey(postId: String): String = "media:$postId"
internal fun commentViewerSourceKey(uri: String): String = "comment:$uri"

@Stable
internal class ViewerBackdrop {
    /** The app as it was when the viewer opened; null when none is open or taking it failed. */
    var picture by mutableStateOf<ImageBitmap?>(null)
        internal set

    /** Where the media was drawn on [picture], in window coordinates. */
    var sourceInWindow by mutableStateOf<Rect?>(null)
        internal set

    internal var layer: GraphicsLayer? = null
    internal var appCoordinates: LayoutCoordinates? = null
    private var appSize: IntSize = IntSize.Zero
    private val sources = HashMap<String, LayoutCoordinates>()

    internal fun register(key: String, coordinates: LayoutCoordinates) {
        sources[key] = coordinates
    }

    internal fun unregister(key: String, coordinates: LayoutCoordinates) {
        if (sources[key] === coordinates) sources.remove(key)
    }

    /**
     * Takes the picture and the media's place now, before the route changes: started undispatched,
     * so the layer is read while it still holds the screen being left.
     */
    fun capture(scope: CoroutineScope, sourceKey: String) {
        val recorded = layer ?: return
        sourceInWindow = sources[sourceKey]?.takeIf { it.isAttached }?.let { coordinates ->
            Rect(coordinates.positionInWindow(), coordinates.size.toSize())
        }?.takeIf { it.width > 0f && it.height > 0f }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            picture = try {
                recorded.toImageBitmap()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (picture == null) sourceInWindow = null
        }
    }

    fun clear() {
        picture = null
        sourceInWindow = null
    }

    internal fun appResized(size: IntSize) {
        if (appSize != IntSize.Zero && size != appSize) clear()
        appSize = size
    }
}

internal val LocalViewerBackdrop = staticCompositionLocalOf<ViewerBackdrop?> { null }

/** Records what the app draws, so [ViewerBackdrop.capture] can take it. */
internal fun Modifier.recordForViewerBackdrop(backdrop: ViewerBackdrop, layer: GraphicsLayer): Modifier =
    this
        .onPlaced {
            backdrop.appCoordinates = it
            backdrop.appResized(it.size)
        }
        .drawWithContent {
            backdrop.layer = layer
            layer.record { this@drawWithContent.drawContent() }
            drawLayer(layer)
        }

/**
 * Draws the picture behind a viewer, where the app was. A node, so it keeps its place across
 * recompositions (review 2026-12-22: a factory-local place was lost on each one, and the picture
 * was drawn at the corner beside a navigation rail).
 */
internal fun Modifier.viewerBackdrop(backdrop: ViewerBackdrop): Modifier = this then ViewerBackdropElement(backdrop)

private data class ViewerBackdropElement(val backdrop: ViewerBackdrop) : ModifierNodeElement<ViewerBackdropNode>() {
    override fun create(): ViewerBackdropNode = ViewerBackdropNode(backdrop)

    override fun update(node: ViewerBackdropNode) {
        node.backdrop = backdrop
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "viewerBackdrop"
    }
}

private class ViewerBackdropNode(var backdrop: ViewerBackdrop) :
    Modifier.Node(),
    LayoutAwareModifierNode,
    DrawModifierNode {
    private var here: LayoutCoordinates? = null

    override fun onPlaced(coordinates: LayoutCoordinates) {
        here = coordinates
    }

    override fun ContentDrawScope.draw() {
        val picture = backdrop.picture
        if (picture != null) {
            val app = backdrop.appCoordinates
            val self = here
            val origin = if (app != null && self != null && app.isAttached && self.isAttached) {
                app.localPositionOf(self, Offset.Zero)
            } else {
                Offset.Zero
            }
            drawImage(picture, topLeft = -origin)
        }
        drawContent()
    }
}

/** Marks the media a viewer opens from, so the viewer can fly out of it and back into it. */
internal fun Modifier.viewerSource(key: String): Modifier = this then ViewerSourceElement(key)

private data class ViewerSourceElement(val key: String) : ModifierNodeElement<ViewerSourceNode>() {
    override fun create(): ViewerSourceNode = ViewerSourceNode(key)

    override fun update(node: ViewerSourceNode) {
        node.update(key)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "viewerSource"
        properties["key"] = key
    }
}

private class ViewerSourceNode(private var key: String) :
    Modifier.Node(),
    LayoutAwareModifierNode,
    CompositionLocalConsumerModifierNode {
    private var coordinates: LayoutCoordinates? = null
    private var backdrop: ViewerBackdrop? = null

    override fun onPlaced(coordinates: LayoutCoordinates) {
        val owner = backdrop ?: currentValueOf(LocalViewerBackdrop).also { backdrop = it } ?: return
        this.coordinates?.takeIf { it !== coordinates }?.let { owner.unregister(key, it) }
        this.coordinates = coordinates
        // Every placement, so the media last placed on screen is the one a viewer flies back to.
        owner.register(key, coordinates)
    }

    fun update(newKey: String) {
        if (newKey == key) return
        val placed = coordinates
        if (placed != null) backdrop?.unregister(key, placed)
        key = newKey
        if (placed != null) backdrop?.register(key, placed)
    }

    override fun onDetach() {
        coordinates?.let { backdrop?.unregister(key, it) }
        coordinates = null
        backdrop = null
    }
}
