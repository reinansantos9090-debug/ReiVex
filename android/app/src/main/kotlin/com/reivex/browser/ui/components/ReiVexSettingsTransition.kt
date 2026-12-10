package com.reivex.browser.ui.components

import android.os.Build
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.reivex.browser.ui.motion.settingsPaneMotion

/** Shared-axis motion in the settings stack only; tabs and live WebView/player hosts stay single-route. */
@Composable
internal fun ReiVexSettingsTransition(
    route: String,
    returning: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (String) -> Unit,
) {
    val parentBackOwner = LocalOnBackPressedDispatcherOwner.current
    val lifecycleOwner = LocalLifecycleOwner.current
    // Outgoing content can still render, but its BackHandlers must not take over the new screen.
    val detachedBackOwner = remember(lifecycleOwner) {
        object : OnBackPressedDispatcherOwner {
            override val lifecycle: Lifecycle get() = lifecycleOwner.lifecycle
            override val onBackPressedDispatcher = OnBackPressedDispatcher()
        }
    }
    val motion = remember(returning) { settingsPaneMotion(returning, Build.VERSION.SDK_INT) }
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(
            targetState = route,
            modifier = Modifier.fillMaxSize().clipToBounds(),
            transitionSpec = {
                var enter = slideInHorizontally(
                    tween(motion.slideMillis, easing = FastOutSlowInEasing),
                    initialOffsetX = motion::incomingOffset,
                ) + fadeIn(tween(motion.fadeInMillis, motion.fadeInDelayMillis, LinearOutSlowInEasing))
                var exit = slideOutHorizontally(
                    tween(motion.slideMillis, easing = FastOutSlowInEasing),
                    targetOffsetX = motion::outgoingOffset,
                ) + fadeOut(tween(motion.fadeOutMillis, easing = FastOutLinearInEasing))
                if (motion.scaleOnBack) {
                    enter += scaleIn(
                        tween(motion.scaleMillis, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)),
                        initialScale = motion.backScale,
                    )
                    exit += scaleOut(
                        tween(motion.scaleMillis, easing = CubicBezierEasing(0.3f, 0f, 1f, 1f)),
                        targetScale = motion.backScale,
                    )
                }
                (enter togetherWith exit).using(null)
            },
            label = "Settings navigation",
        ) { visibleRoute ->
            val current = visibleRoute == route
            val shield = if (current) Modifier else Modifier
                .clearAndSetSemantics { hideFromAccessibility() }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    }
                }
            Box(Modifier.fillMaxSize().then(shield)) {
                CompositionLocalProvider(
                    LocalOnBackPressedDispatcherOwner provides if (current) parentBackOwner ?: detachedBackOwner else detachedBackOwner,
                ) {
                    content(visibleRoute)
                }
            }
        }
    }
}
