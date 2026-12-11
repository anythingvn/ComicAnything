package com.comicanything.reader.ui.reader

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Full-screen reading: the status and navigation bars are shown and hidden together with the
 * reader's own controls, and are always restored when the reader is closed. The screen also stays
 * awake meanwhile, since a dense page can take longer to read than the screen timeout.
 */
@Composable
internal fun FullScreenEffect(controlsVisible: Boolean) {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val window = (view.context as? Activity)?.window ?: return

    DisposableEffect(window) {
        val previousCutoutMode =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) window.attributes.layoutInDisplayCutoutMode else null
        // Draw behind the system bars, so showing or hiding them never resizes the page.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        onDispose {
            WindowCompat.getInsetsController(window, view).show(WindowInsetsCompat.Type.systemBars())
            WindowCompat.setDecorFitsSystemWindows(window, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && previousCutoutMode != null) {
                window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = previousCutoutMode }
            }
        }
    }

    LaunchedEffect(window, controlsVisible) {
        val insetsController = WindowCompat.getInsetsController(window, view)
        // A swipe from the edge peeks at the bars without leaving full screen.
        insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (controlsVisible) {
            insetsController.show(WindowInsetsCompat.Type.systemBars())
        } else {
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}

/** While [locked], holds the screen the way it is now, so reading lying down doesn't flip it. */
@Composable
internal fun RotationLockEffect(locked: Boolean) {
    val activity = LocalView.current.context as? Activity ?: return
    DisposableEffect(activity, locked) {
        if (locked) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        onDispose {
            if (locked) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

/**
 * Space the reader's top and bottom controls must keep clear. Ignores whether the bars are
 * currently shown, so the controls don't jump while they animate out.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun readerControlsInsets(): WindowInsets =
    WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
