package com.reivex.browser.ui.components

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier

/** Only the selected route is composed. Its caller retains per-route saveable state. */
@Composable
internal fun <T> ReiVexPageTransition(
    page: T,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        key(page) { content(page) }
    }
}
