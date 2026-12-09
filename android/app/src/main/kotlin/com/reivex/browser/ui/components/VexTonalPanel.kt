package com.reivex.browser.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Low-tonal grouping for app-owned lists and tools; no added borders or elevation. */
@Composable
internal fun VexTonalPanel(
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(12.dp),
    verticalSpacing: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(padding), verticalArrangement = Arrangement.spacedBy(verticalSpacing), content = content)
    }
}


/** Task summaries use the same shape and spacing regardless of transfer protocol. */
@Composable
internal fun VexTransferCard(
    color: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surfaceContainerLow,
    verticalPaddingDp: Int = 16,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardDefaults.shape,
        color = color,
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = verticalPaddingDp.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

/** A real percentage, or the compact indeterminate indicator when the total is unknown. */
@Composable
internal fun VexTransferProgress(progress: Float?, modifier: Modifier = Modifier) {
    val sized = modifier.size(24.dp)
    if (progress == null) {
        CircularProgressIndicator(modifier = sized, strokeWidth = 5.dp)
    } else {
        CircularProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = sized, strokeWidth = 5.dp)
    }
}
