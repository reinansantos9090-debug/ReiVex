package com.reivex.browser.downloads

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.Locale

/**
 * Renders only measurements delivered by the caller. It does not read the store,
 * inspect files, or schedule a timer. Recomposition keys should include the
 * persisted byte count so equal consecutive rates can still be sampled.
 */
@Composable
internal fun TransferSpeedChart(
    transferId: String,
    generation: Long,
    measuredBytesPerSecond: Long?,
    downloadedBytes: Long?,
    paused: Boolean,
    bitsPerSecond: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val history = remember(transferId) { TransferSpeedHistoryState() }
    var revision by remember { mutableStateOf(0) }

    LaunchedEffect(transferId, generation, measuredBytesPerSecond, downloadedBytes, paused) {
        val observed = history.observe(
            transferId = transferId,
            generation = generation,
            elapsedRealtimeMs = SystemClock.elapsedRealtime(),
            measuredBytesPerSecond = measuredBytesPerSecond,
            paused = paused,
        )
        if (observed) revision++
    }
    DisposableEffect(history) {
        onDispose { history.clear() }
    }

    // Reading revision subscribes this composable to the bounded history updates.
    @Suppress("UNUSED_VARIABLE") val stateRevision = revision
    val points = history.snapshot(transferId, generation)
    val latest = points.lastOrNull()
    val summary = remember(points) { summarizeTransferSpeed(points) }
    val accent = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val title = "Velocidade por transferência"
    val status = when {
        paused -> "Download pausado"
        latest == null -> "Aguardando medições reais"
        latest.bytesPerSecond == null -> "Velocidade desconhecida"
        else -> "Velocidade atual: ${formatTransferRate(latest.bytesPerSecond, bitsPerSecond)}"
    }
    val chartDescription = buildString {
        append(title).append(". ").append(status)
        if (summary != null) append(". Série de medições desta tela.")
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(status, style = MaterialTheme.typography.bodySmall, color = muted)
        if (summary != null) Text(
            "Nas medições desta tela: média ${formatTransferRate(summary.averageBytesPerSecond, bitsPerSecond)} · " +
                "pico ${formatTransferRate(summary.peakBytesPerSecond, bitsPerSecond)}",
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        Canvas(
            Modifier.fillMaxWidth().height(112.dp)
                .semantics { contentDescription = chartDescription },
        ) {
            val left = 1f
            val right = size.width - 1f
            val top = 4f
            val bottom = size.height - 4f
            repeat(3) { index ->
                val y = top + (bottom - top) * index / 2f
                drawLine(grid, Offset(left, y), Offset(right, y), strokeWidth = 1.dp.toPx())
            }
            val known = points.mapNotNull { point ->
                point.bytesPerSecond?.let { point to it }
            }
            if (known.isEmpty()) return@Canvas
            val firstTime = points.firstOrNull()?.elapsedRealtimeMs ?: known.first().first.elapsedRealtimeMs
            val lastTime = points.lastOrNull()?.elapsedRealtimeMs ?: known.last().first.elapsedRealtimeMs
            val timeSpan = (lastTime - firstTime).coerceAtLeast(1L).toFloat()
            val peak = known.maxOf { it.second }.coerceAtLeast(1L).toFloat()
            var previous: Offset? = null
            var previousTime = Long.MIN_VALUE
            points.forEach { point ->
                val value = point.bytesPerSecond
                if (value == null) {
                    previous = null
                    return@forEach
                }
                val x = left + (right - left) *
                    ((point.elapsedRealtimeMs - firstTime).toFloat() / timeSpan)
                val y = bottom - (bottom - top) * (value.toFloat() / peak)
                val current = Offset(x, y)
                if (previous != null && point.elapsedRealtimeMs > previousTime) {
                    drawLine(accent, previous!!, current, 2.dp.toPx(), cap = StrokeCap.Round)
                } else {
                    drawCircle(accent, 3.dp.toPx(), current)
                }
                previous = current
                previousTime = point.elapsedRealtimeMs
            }
        }
    }
}

private fun formatTransferRate(bytesPerSecond: Long, bitsPerSecond: Boolean): String {
    if (bitsPerSecond) return formatBitsPerSecond(bytesPerSecond)
    var value = bytesPerSecond.toDouble()
    val units = arrayOf("B/s", "KiB/s", "MiB/s", "GiB/s")
    var unit = 0
    while (value >= 1024.0 && unit < units.lastIndex) {
        value /= 1024.0
        unit++
    }
    return String.format(Locale.ROOT, "%.1f %s", value, units[unit])
}
