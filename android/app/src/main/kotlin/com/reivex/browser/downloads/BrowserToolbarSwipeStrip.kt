package com.reivex.browser.downloads

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal const val BROWSER_TOOLBAR_SWIPE_PREF = "browser_toolbar_swipe_v1"

/** A separate strip ensures gestures cannot take over the address field, WebView or buttons. */
@Composable
internal fun BrowserToolbarSwipeStrip(order: List<String>, active: String, onSwitch: (String) -> Unit) {
    val latestOrder by rememberUpdatedState(order)
    val latestActive by rememberUpdatedState(active)
    val switch by rememberUpdatedState(onSwitch)
    val index = order.indexOf(active)
    val accessible = buildList {
        order.getOrNull(index - 1)?.let { id -> add(CustomAccessibilityAction("Guia anterior") { switch(id); true }) }
        if (index >= 0) order.getOrNull(index + 1)?.let { id ->
            add(CustomAccessibilityAction("Próxima guia") { switch(id); true })
        }
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Box(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics(mergeDescendants = true) { customActions = accessible }
                .pointerInput(active) {
                    val threshold = 48.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = true)
                        val startOrder = latestOrder.toList()
                        val startTab = latestActive
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.size != 1) break
                            val change = event.changes.single()
                            if (change.id != down.id || change.isConsumed) break
                            if (!change.pressed) {
                                if (latestActive != startTab) break
                                val delta = change.position - down.position
                                val decision = BrowserToolbarSwipePolicy.destination(
                                    BrowserToolbarSwipePolicy.Context(
                                        enabled = true, normalProfile = true,
                                        gestureStartOrder = startOrder, currentOrder = latestOrder,
                                        activeTabId = startTab, minDistancePx = threshold,
                                    ),
                                    delta.x, delta.y,
                                )
                                decision.targetTabId?.let { target -> change.consume(); switch(target) }
                                break
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Text("Deslize para trocar de guia", Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                style = MaterialTheme.typography.bodySmall)
        }
    }
}
