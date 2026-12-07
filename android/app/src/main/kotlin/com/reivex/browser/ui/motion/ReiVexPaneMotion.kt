package com.reivex.browser.ui.motion

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.annotation.RequiresApi
import com.reivex.browser.R
import com.reivex.browser.ui.preferences.ReiVexAppearancePreferences
import androidx.compose.ui.graphics.toArgb
import com.reivex.browser.ui.theme.ReiVexTokens
import com.reivex.browser.ui.theme.reivexTonalColorScheme
import com.reivex.browser.ui.theme.resolveReiVexDarkTheme

private const val INTERNAL_PANE = "com.reivex.browser.extra.INTERNAL_PANE_MOTION"
private const val PANE_ORIGIN_STATE = "reivex.pane.has_internal_origin"

/** Keep Android's normal transitions for shares, file viewers and other external launches. */
internal fun startReiVexPane(context: Context, intent: Intent) {
    if (intent.component?.packageName != context.packageName) {
        context.startActivity(intent)
        return
    }

    val launch = Intent(intent).putExtra(INTERNAL_PANE, true)
    context.startActivity(launch)
    if (Build.VERSION.SDK_INT < 34) context.hostActivity()?.overrideLegacyPaneMotion()
}

/** Matches Activity open/back chrome to the Compose route transitions within the shell. */
internal class ReiVexPaneMotion(
    private val activity: Activity,
    private val originalBrowserChrome: Boolean = false,
) {
    private var hasInternalOrigin = false

    fun onCreate(intent: Intent, savedState: Bundle?) {
        // singleTop can receive other requests, but they do not change the Activity underneath.
        hasInternalOrigin = savedState?.getBoolean(PANE_ORIGIN_STATE)
            ?: intent.getBooleanExtra(INTERNAL_PANE, false)
        val backgroundColor = activity.paneBackgroundColor(originalBrowserChrome)
        activity.window.setBackgroundDrawable(ColorDrawable(backgroundColor))
        if (hasInternalOrigin && Build.VERSION.SDK_INT >= 34) {
            val enabled = paneMotionEnabled(activity)
            install(Activity.OVERRIDE_TRANSITION_OPEN, enabled, backgroundColor)
            install(Activity.OVERRIDE_TRANSITION_CLOSE, enabled, backgroundColor)
        }
    }

    fun onSaveInstanceState(state: Bundle) {
        state.putBoolean(PANE_ORIGIN_STATE, hasInternalOrigin)
    }

    fun beforeFinish() {
        // Honor a motion preference changed while the pane was still open.
        if (hasInternalOrigin && Build.VERSION.SDK_INT >= 34) {
            install(Activity.OVERRIDE_TRANSITION_CLOSE, paneMotionEnabled(activity), activity.paneBackgroundColor(originalBrowserChrome))
        }
    }

    fun afterFinish() {
        if (hasInternalOrigin && Build.VERSION.SDK_INT < 34) activity.overrideLegacyPaneMotion()
    }

    @RequiresApi(34)
    private fun install(type: Int, enabled: Boolean, backgroundColor: Int) {
        activity.overrideActivityTransition(type, enterAnimation(enabled), exitAnimation(enabled), backgroundColor)
    }
}

private fun Activity.paneBackgroundColor(originalBrowserChrome: Boolean = false): Int {
    val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    val preferences = ReiVexAppearancePreferences(this)
    val dark = resolveReiVexDarkTheme(preferences.themeMode(), systemDark)
    if (originalBrowserChrome) return (if (dark) ReiVexTokens.Colors.background else ReiVexTokens.Colors.lightBackground).toArgb()
    return reivexTonalColorScheme(this, dark, preferences.dynamicColors()).background.toArgb()
}

private fun enterAnimation(enabled: Boolean) = if (enabled) R.anim.reivex_pane_enter else 0
private fun exitAnimation(enabled: Boolean) = if (enabled) R.anim.reivex_pane_exit else 0

private fun paneMotionEnabled(context: Context): Boolean {
    if (ReiVexAppearancePreferences(context).animationsDisabled()) return false
    val motionEnabled = if (Build.VERSION.SDK_INT >= 26) {
        ValueAnimator.areAnimatorsEnabled()
    } else {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    return motionEnabled &&
        Settings.Global.getFloat(context.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) > 0f
}

@Suppress("DEPRECATION")
private fun Activity.overrideLegacyPaneMotion() {
    val enabled = paneMotionEnabled(this)
    val enter = enterAnimation(enabled)
    val exit = exitAnimation(enabled)
    if (Build.VERSION.SDK_INT >= 33) overridePendingTransition(enter, exit, paneBackgroundColor())
    else overridePendingTransition(enter, exit)
}

private fun Context.hostActivity(): Activity? {
    var current = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        val base = current.baseContext ?: return null
        if (base === current) break
        current = base
    }
    return null
}
