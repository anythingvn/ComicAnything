package com.comicanything.reader.ui.reader

import android.app.Activity
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/** The brightness value meaning "whatever the phone is set to". */
const val SYSTEM_BRIGHTNESS = -1f

/** Dim enough for a dark room, without ever making the screen impossible to see. */
const val MIN_BRIGHTNESS = 0.01f

private val EDGE_WIDTH = 40.dp

/**
 * Wraps a reader so that swiping up or down its left edge changes the screen brightness. The
 * brightness applies only while the reader is open; the phone's own setting is left alone.
 */
@Composable
internal fun BrightnessSwipeArea(
    brightness: Float,
    onChange: (Float) -> Unit,
    onChangeFinished: () -> Unit,
    content: @Composable () -> Unit
) {
    ReaderBrightnessEffect(brightness)

    val context = LocalContext.current
    val current by rememberUpdatedState(brightness)
    val change by rememberUpdatedState(onChange)
    val finished by rememberUpdatedState(onChangeFinished)
    var dragging by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectEdgeDrag(
                    startingLevel = {
                        if (current >= 0f) current
                        else Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
                    },
                    onLevel = {
                        dragging = true
                        change(it)
                    },
                    onEnd = {
                        dragging = false
                        finished()
                    }
                )
            }
    ) {
        content()
        if (dragging) {
            Text(
                "Brightness ${(brightness * 100).roundToInt()}%",
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun ReaderBrightnessEffect(brightness: Float) {
    val view = LocalView.current
    val window = (view.context as? Activity)?.window ?: return

    fun apply(level: Float) {
        if (window.attributes.screenBrightness != level) {
            window.attributes = window.attributes.apply { screenBrightness = level }
        }
    }

    SideEffect {
        apply(if (brightness < 0f) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else brightness)
    }
    DisposableEffect(window) {
        onDispose { apply(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) }
    }
}

/**
 * A one-finger vertical drag that starts at the left edge. It is taken before the page beneath can
 * treat it as a scroll or a pan; taps and sideways swipes are left alone.
 */
private suspend fun PointerInputScope.detectEdgeDrag(
    startingLevel: () -> Float,
    onLevel: (Float) -> Unit,
    onEnd: () -> Unit
) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (down.position.x > EDGE_WIDTH.toPx()) return@awaitEachGesture
        var level = 0f
        var dragging = false
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val finger = event.changes.firstOrNull { it.id == down.id }
            if (finger == null || !finger.pressed || event.changes.count { it.pressed } > 1) break
            if (!dragging) {
                val moved = finger.position - down.position
                if (abs(moved.x) > viewConfiguration.touchSlop && abs(moved.x) >= abs(moved.y)) break
                if (abs(moved.y) <= viewConfiguration.touchSlop) continue
                dragging = true
                level = startingLevel()
            }
            // Most of the screen's height takes it from darkest to brightest.
            val step = (finger.previousPosition.y - finger.position.y) / (size.height * 0.7f)
            level = (level + step).coerceIn(MIN_BRIGHTNESS, 1f)
            onLevel(level)
            finger.consume()
        }
        if (dragging) onEnd()
    }
}
