package com.reivex.browser.downloads

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/** Own the custom view requested by WebView's Fullscreen API, including Back and disposal. */
internal class BrowserFullscreen(private val activity:Activity) {
    private var container:FrameLayout?=null
    private var callback:WebChromeClient.CustomViewCallback?=null
    private var previousVisibleBars = WindowInsetsCompat.Type.systemBars()
    private var previousBehavior=0
    private var previousOrientation:Int?=null
    private var fullscreenWasSet=false
    val active:Boolean get()=container!=null

    fun show(view:View,result:WebChromeClient.CustomViewCallback) {
        val decor = activity.window.peekDecorView() as? ViewGroup
        if (active || activity.isFinishing || activity.isDestroyed ||
            decor == null || !decor.isAttachedToWindow || view.parent != null) {
            result.onCustomViewHidden()
            return
        }
        val insets = ViewCompat.getRootWindowInsets(decor)
        previousVisibleBars = if (insets == null) WindowInsetsCompat.Type.systemBars() else
            listOf(WindowInsetsCompat.Type.statusBars(), WindowInsetsCompat.Type.navigationBars(),
                WindowInsetsCompat.Type.captionBar(), WindowInsetsCompat.Type.systemOverlays())
                .filter { insets.isVisible(it) }.fold(0) { mask, type -> mask or type }
        val controls=WindowCompat.getInsetsController(activity.window,decor)
        previousBehavior=controls.systemBarsBehavior
        fullscreenWasSet=activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN != 0
        val holder = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            keepScreenOn = true
            addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        decor.addView(holder, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        callback = result
        container = holder
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        val orientation = BrowserFullscreenPolicy.orientationRequest(
            landscape = BrowserMaintenancePreferences(activity).landscapeFullscreen(),
            multiWindow = activity.isInMultiWindowMode,
        )
        if (orientation != null && orientation != activity.requestedOrientation) {
            val before = activity.requestedOrientation
            // Some device/form-factor policies disallow locking the Activity.
            // The WebView custom view must still enter and exit fullscreen.
            if (runCatching { activity.requestedOrientation = orientation }.isSuccess) {
                previousOrientation = before
            }
        }
        controls.systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controls.hide(WindowInsetsCompat.Type.systemBars())
    }
    fun hide(notifyWebView: Boolean = true) {
        val holder=container ?: return
        container=null
        holder.removeAllViews()
        (holder.parent as? ViewGroup)?.removeView(holder)
        val orientationToRestore = previousOrientation
        previousOrientation = null
        orientationToRestore?.let { runCatching { activity.requestedOrientation = it } }
        if(!fullscreenWasSet)activity.window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        val controls=WindowCompat.getInsetsController(activity.window,activity.window.decorView)
        controls.systemBarsBehavior=previousBehavior
        val previouslyHidden = WindowInsetsCompat.Type.systemBars() and previousVisibleBars.inv()
        if (previouslyHidden != 0) controls.hide(previouslyHidden)
        if (previousVisibleBars != 0) controls.show(previousVisibleBars)
        val done=callback;callback=null
        if (notifyWebView) done?.onCustomViewHidden()
    }
}
