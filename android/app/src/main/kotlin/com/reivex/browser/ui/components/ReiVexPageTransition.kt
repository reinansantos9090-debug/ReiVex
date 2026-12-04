package com.reivex.browser.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import android.animation.ValueAnimator
import com.reivex.browser.ui.preferences.ReiVexAppearancePreferences
import androidx.compose.ui.Modifier

/** Centered zoom/fade for full pages. System animation scale is honored by Compose. */
@Composable
internal fun <T> ReiVexPageTransition(
    page: T,
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember(context) { ReiVexAppearancePreferences(context) }
    var reduceMotion by remember(preferences) { mutableStateOf(preferences.animationsDisabled()) }
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "reduce_motion") reduceMotion = preferences.animationsDisabled()
        }
        preferences.addListener(listener)
        onDispose { preferences.removeListener(listener) }
    }
    val animationsEnabled = !reduceMotion && (android.os.Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())
    Surface(modifier = modifier, color = MaterialTheme.colorScheme.background) {
        AnimatedContent(
            targetState = page,
            modifier = Modifier.fillMaxSize(),
            label = label,
            transitionSpec = {
                if (!animationsEnabled) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    val scale = tween<Float>(220, easing = LinearEasing)
                    // Let the old text fade before the new page becomes prominent.
                    // This preserves the zoom on both pages without a strong double image.
                    val entry = scaleIn(scale, initialScale = 0.90f) +
                        fadeIn(tween(165, delayMillis = 55, easing = LinearEasing))
                    val exit = scaleOut(scale, targetScale = 0.90f) +
                        fadeOut(tween(132, easing = LinearEasing))
                    entry.togetherWith(exit).using(SizeTransform(clip = true) { _, _ -> snap() })
                }
            },
        ) { destination ->
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                content(destination)
            }
        }
    }
}
