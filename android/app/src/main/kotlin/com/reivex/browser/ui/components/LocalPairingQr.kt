package com.reivex.browser.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.floor

@Composable
internal fun LocalPairingQr(value: String, modifier: Modifier = Modifier) {
    val matrix = remember(value) { encodeLocalPairingQr(value) } ?: return
    Canvas(modifier.size(196.dp).semantics { contentDescription = "QR Code da conexão local" }) {
        // Draw each module on whole pixels; preserve the white quiet zone in dark mode.
        val step = floor(minOf(size.width / matrix.width, size.height / matrix.height))
        if (step < 1f) return@Canvas
        val left = floor((size.width - matrix.width * step) / 2)
        val top = floor((size.height - matrix.height * step) / 2)
        drawRect(Color.White)
        val module = Size(step, step)
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
            if (matrix.get(x, y)) drawRect(Color.Black, topLeft = Offset(left + x * step, top + y * step), size = module)
        }
    }
}
