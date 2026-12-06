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
import kotlinx.coroutines.delay

/** Hydrates the graph from runner samples, not from changes in the visible queue. */
@Composable
internal fun DownloadMeasuredSpeedChart(item: DownloadItem, bitsPerSecond: Boolean) {
    val dedicatedStream = item.json.optBoolean("hls") || item.json.optBoolean("adaptiveDash")
    val key = remember(item.id, dedicatedStream) {
        if (dedicatedStream) null else DownloadHttpSpeedTelemetry.transferId(item.id)
    }
    val generation = item.generation
    val registry = DownloadHttpSpeedTelemetry.history
    var snapshot by remember(key, generation) {
        mutableStateOf(key?.let { registry.snapshot(it, generation) })
    }
    val running = item.state == "DOWNLOADING"
    LaunchedEffect(key, generation, running) {
        if (key == null) return@LaunchedEffect
        do {
            snapshot = registry.snapshot(key, generation)
            if (!running && snapshot == null) break
            delay(if (running) 1_000 else 5_000)
        } while (true)
    }
    val measured = snapshot
    if (measured == null) {
        TransferSpeedChart(
            transferId = "${item.id}:$generation",
            measuredBytesPerSecond = (item.json.opt("speed") as? Number)?.toLong()?.takeIf { running && it > 0L },
            downloadedBytes = item.bytes,
            paused = item.state == "PAUSED",
            bitsPerSecond = bitsPerSecond,
        )
        return
    }
    val points = remember(measured.samples) {
        measured.samples.map { TransferSpeedPoint(it.endElapsedMillis, it.bytesPerSecond) }
    }
    val summary = remember(measured.samples) {
        var knownBytes = 0.0
        var duration = 0.0
        var peak = 0L
        var count = 0
        for (sample in measured.samples) {
            val bytes = sample.bytes ?: continue
            val rate = sample.bytesPerSecond ?: continue
            knownBytes += bytes.toDouble()
            duration += (sample.endElapsedMillis - sample.startElapsedMillis).toDouble()
            count++
            peak = maxOf(peak, rate)
        }
        if (count == 0 || duration <= 0.0) null
        else TransferSpeedSummary(count, (knownBytes * 1_000 / duration).toLong().coerceIn(0L, peak), peak)
    }
    val last = points.lastOrNull()?.bytesPerSecond
    val status = when {
        item.state == "PAUSED" -> "Download pausado"
        last == null -> "Sem medição no intervalo mais recente"
        running && measured.active -> "Última medição: ${formatTransferRate(last, bitsPerSecond)}"
        else -> "Última medição da tentativa: ${formatTransferRate(last, bitsPerSecond)}"
    }
    SpeedChartPlot(
        points, summary, "Dados recebidos por HTTP", status, "Na janela de recebimento da tentativa",
        bitsPerSecond, Modifier,
    )
}

/**
 * Renders only measurements delivered by the caller. It does not read the store,
 * inspect files, or schedule a timer. Recomposition keys should include the
 * persisted byte count so equal consecutive rates can still be sampled.
 */
@Composable
internal fun TransferSpeedChart(
    transferId: String,
    measuredBytesPerSecond: Long?,
    downloadedBytes: Long?,
    paused: Boolean,
    bitsPerSecond: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val history = remember(transferId) { TransferSpeedHistoryState() }
    var revision by remember { mutableStateOf(0) }

    LaunchedEffect(transferId, measuredBytesPerSecond, downloadedBytes, paused) {
        val observed = history.observe(
            transferId = transferId,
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
    val points = if (history.transferId == transferId) history.snapshot() else emptyList()
    val latest = points.lastOrNull()
    val summary = remember(points) { summarizeTransferSpeed(points) }
    val status = when {
        paused -> "Download pausado"
        latest == null -> "Aguardando medições reais"
        latest.bytesPerSecond == null -> "Velocidade desconhecida"
        else -> "Velocidade atual: ${formatTransferRate(latest.bytesPerSecond, bitsPerSecond)}"
    }
    SpeedChartPlot(points, summary, "Progresso informado pela fila", status, "Nesta tela", bitsPerSecond, modifier)
}

@Composable
private fun SpeedChartPlot(
    points: List<TransferSpeedPoint>,
    summary: TransferSpeedSummary?,
    title: String,
    status: String,
    summaryLabel: String,
    bitsPerSecond: Boolean,
    modifier: Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val chartDescription = "$title. $status."
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(status, style = MaterialTheme.typography.bodySmall, color = muted)
        if (summary != null) Text(
            "$summaryLabel: média ${formatTransferRate(summary.averageBytesPerSecond, bitsPerSecond)} · " +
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
