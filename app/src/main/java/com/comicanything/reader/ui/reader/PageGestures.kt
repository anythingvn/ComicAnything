package com.comicanything.reader.ui.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.unit.IntSize

private const val MAX_PAGE_ZOOM = 4f

/** How far a double tap zooms in. */
const val DOUBLE_TAP_ZOOM = 2.5f

/**
 * Taps on a page. A tap near either side acts at once, so pages can be turned as fast as you like.
 * A tap in the middle waits a moment in case it is the first of two: a double tap zooms.
 */
suspend fun PointerInputScope.detectPageTaps(
    onLeftTap: () -> Unit,
    onRightTap: () -> Unit,
    onMiddleTap: () -> Unit,
    onDoubleTap: (Offset) -> Unit
) {
    awaitEachGesture {
        awaitFirstDown()
        val up = waitForUpOrCancellation() ?: return@awaitEachGesture
        up.consume()
        when {
            up.position.x < size.width * 0.35f -> onLeftTap()
            up.position.x > size.width * 0.65f -> onRightTap()
            withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) { awaitFirstDown() } == null -> onMiddleTap()
            else -> waitForUpOrCancellation()?.let { second ->
                second.consume()
                onDoubleTap(second.position)
            }
        }
    }
}

/** How far into a page the reader has zoomed, and which part of it is on screen. */
class PageZoom {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    /** Two fingers pinching, or one dragging a zoomed page. */
    fun transform(pan: Offset, zoom: Float, size: IntSize) {
        scale = (scale * zoom).coerceIn(1f, MAX_PAGE_ZOOM)
        offset = keptOnScreen(offset + pan, size)
    }

    /** A double tap: zooms in on the point tapped, or back out if already zoomed. */
    fun toggle(tap: Offset, size: IntSize) {
        if (scale > 1f) {
            reset()
            return
        }
        scale = DOUBLE_TAP_ZOOM
        // The page is scaled about its centre; shift it so the tapped point stays under the finger.
        val centre = Offset(size.width / 2f, size.height / 2f)
        offset = keptOnScreen((centre - tap) * (scale - 1f), size)
    }

    private fun keptOnScreen(wanted: Offset, size: IntSize): Offset {
        val maxX = size.width * (scale - 1f) / 2f
        val maxY = size.height * (scale - 1f) / 2f
        return Offset(wanted.x.coerceIn(-maxX, maxX), wanted.y.coerceIn(-maxY, maxY))
    }
}

/** Zoom that goes back to the whole page whenever [page] changes. */
@Composable
fun rememberPageZoom(page: Int): PageZoom {
    val zoom = remember { PageZoom() }
    LaunchedEffect(page) { zoom.reset() }
    return zoom
}
