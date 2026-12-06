package com.reivex.browser.medialibrary.video

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Window changes belong only to the video view; browsing/downloading keep their own layout. */
@Composable
internal fun ApplyLocalVideoWindow(fullscreen: Boolean, pip: Boolean, rotationMode: String = "auto", immersiveMode: String = "always") {
    val activity = LocalContext.current.videoActivity() ?: return
    val hide = fullscreen && !pip && useVideoImmersiveMode(immersiveMode, LocalConfiguration.current.orientation)
    DisposableEffect(activity, hide) {
        val window = activity.window
        val decor = window.decorView
        val controller = WindowCompat.getInsetsController(window, decor)
        val systemBars = WindowInsetsCompat.Type.systemBars()
        val previousBehavior = controller.systemBarsBehavior
        val previousInsets = ViewCompat.getRootWindowInsets(decor)
        val statusWasVisible = previousInsets?.isVisible(WindowInsetsCompat.Type.statusBars()) != false
        val navigationWasVisible = previousInsets?.isVisible(WindowInsetsCompat.Type.navigationBars()) != false
        if (hide) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(systemBars)
        }
        onDispose {
            if (hide) {
                controller.systemBarsBehavior = previousBehavior
                if (statusWasVisible) controller.show(WindowInsetsCompat.Type.statusBars())
                if (navigationWasVisible) controller.show(WindowInsetsCompat.Type.navigationBars())
            }
        }
    }
    DisposableEffect(activity, fullscreen, pip, rotationMode) {
        val direction = if (fullscreen && !pip) when (rotationMode) {
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            "landscape" -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        } else null
        val previous = activity.requestedOrientation
        val changed = direction != null && direction != previous && runCatching {
            activity.requestedOrientation = direction
        }.isSuccess
        onDispose {
            if (changed && activity.requestedOrientation == direction) runCatching { activity.requestedOrientation = previous }
        }
    }
}

internal fun Context.videoActivity(): Activity? {
    var current = this
    repeat(12) {
        if (current is Activity) return current as Activity
        val wrapped = (current as? ContextWrapper)?.baseContext ?: return null
        if (wrapped === current) return null
        current = wrapped
    }
    return null
}

internal fun useVideoImmersiveMode(setting: String, orientation: Int): Boolean = when (setting) {
    "never" -> false
    "landscape" -> orientation == Configuration.ORIENTATION_LANDSCAPE
    else -> true
}
