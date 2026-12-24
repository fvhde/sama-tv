package com.perso.samatv.ui.reader

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs

/** Pinch zoom of what fills the reader: [offset] is where its top left corner is, in screen pixels. */
internal class ZoomState {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    private var size = IntSize.Zero

    val zoomed: Boolean get() = scale > 1.01f

    /** Zooms by [factor], what is under [centroid] staying there. */
    fun zoomBy(factor: Float, centroid: Offset) {
        val next = (scale * factor).coerceIn(1f, MAX_ZOOM)
        val real = next / scale
        scale = next
        moveTo(centroid - (centroid - offset) * real)
    }

    /** Moves the zoomed picture, never past its edges; returns how much it moved. */
    fun panBy(delta: Offset): Offset {
        val before = offset
        moveTo(offset + delta)
        return offset - before
    }

    /** The screen's size, which changes when it turns. */
    fun resize(size: IntSize) {
        this.size = size
        moveTo(offset)
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    /** Double tap: zoom in there, or back out. */
    suspend fun toggle(at: Offset) {
        animate(scale, if (zoomed) 1f else DOUBLE_TAP_ZOOM) { value, _ -> zoomBy(value / scale, at) }
    }

    private fun moveTo(target: Offset) {
        offset = Offset(
            target.x.coerceIn(size.width * (1 - scale), 0f),
            target.y.coerceIn(size.height * (1 - scale), 0f),
        )
    }

    private companion object {
        const val MAX_ZOOM = 4f
        const val DOUBLE_TAP_ZOOM = 2.2f
    }
}

internal fun Modifier.zoomed(zoom: ZoomState): Modifier = graphicsLayer {
    transformOrigin = TransformOrigin(0f, 0f)
    scaleX = zoom.scale
    scaleY = zoom.scale
    translationX = zoom.offset.x
    translationY = zoom.offset.y
}

/**
 * Two fingers zoom and move; once zoomed, one finger moves too. Seen before the list or the pager
 * underneath, which only get what isn't handled here.
 *
 * [scrollBy]: for a list, scrolls it by that many screen pixels and returns what it couldn't use.
 * A mostly vertical drag is then left to the list, with its fling.
 */
internal suspend fun PointerInputScope.zoomGestures(zoom: ZoomState, scrollBy: ((Float) -> Float)? = null) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    var total = Offset.Zero
    var handled = false
    var listDrag = false
    fun move(pan: Offset) {
        zoom.panBy(Offset(pan.x, if (scrollBy != null) scrollBy(pan.y) else pan.y))
    }
    do {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val fingers = event.changes.count { it.pressed }
        val pan = event.calculatePan()
        if (fingers >= 2) {
            handled = true
            val centroid = event.calculateCentroid()
            if (centroid.isSpecified) zoom.zoomBy(event.calculateZoom(), centroid)
            move(pan)
        } else if (handled) {
            // One finger left after a pinch, or a drag taken over below.
            move(pan)
        } else if (zoom.zoomed) {
            total += pan
            if (!listDrag && total.getDistance() > viewConfiguration.touchSlop) {
                if (scrollBy == null || abs(total.x) > abs(total.y)) handled = true else listDrag = true
            }
            if (handled) move(pan) else if (listDrag) zoom.panBy(Offset(pan.x, 0f))
        }
        if (handled) event.changes.forEach { it.consume() }
    } while (event.changes.any { it.pressed })
}
