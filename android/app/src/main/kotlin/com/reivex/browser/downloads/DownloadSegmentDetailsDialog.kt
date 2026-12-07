package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation

@Composable
internal fun DownloadSegmentDetailsDialog(item: DownloadItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val inspected by DownloadRangeInspection.samples.collectAsStateWithLifecycle()
    val override = item.json.optInt(DOWNLOAD_ITEM_CONNECTIONS)
    val plan by produceState<Int?>(null, item.id, override) {
        val global = ReiVexPreferences(context.applicationContext).getPreference("downloads.connections", "4")
        value = downloadConnectionCount(global, override)
    }
    LaunchedEffect(item.id, item.generation, item.state, lifecycle) {
        if (item.state != "DOWNLOADING") return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val lease = DownloadRangeInspection.open(item.id, item.generation)
            try { awaitCancellation() } finally { DownloadRangeInspection.close(lease) }
        }
    }
    val live = inspected?.takeIf { item.state == "DOWNLOADING" && it.lease.id == item.id && it.lease.generation == item.generation && it.observed }
    val details = downloadSegmentDetails(item, plan, live)
    fun size(value: Long) = Formatter.formatFileSize(context, value)
    VexAlertDialog(
        shape = RoundedCornerShape(24.dp),
        onDismissRequest = onDismiss,
        title = { Text("Partes e conexões") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Medições", style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary)
                        details.plannedConnections?.let { Text("Limite configurado: $it") }
                        Text(details.currentConnections?.let { "Respostas de faixa em leitura: $it" }
                            ?: "Respostas de faixa em leitura: sem medição.")
                        Text("A medição começa ao abrir esta tela e não conta conexões TCP.",
                            style = MaterialTheme.typography.bodySmall)
                        details.observedBytes?.let { Text("Bytes registrados: ${size(it)}") }
                        details.observedBytesPerSecond?.let { Text("Velocidade registrada: ${size(it)}/s") }
                        details.committedRangeBytes?.let { Text("Faixas confirmadas em disco: ${size(it)}") }
                        if (details.committedRanges == null) Text("Não há mapa confirmado de faixas para esta tarefa.")
                    }
                }
                live?.active?.map { it.range }?.sortedBy { it.start }?.let { ranges ->
                    if (ranges.isNotEmpty()) item { Text("Faixas em leitura", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                    items(ranges) { Text("Bytes ${it.start} a ${it.endExclusive - 1}") }
                }
                val saved = details.committedRanges.orEmpty()
                if (saved.isNotEmpty()) item { Text("Faixas gravadas", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
                items(saved) { Text("Bytes ${it.start} a ${it.endExclusive - 1}") }
                if (details.omittedRangeCount > 0) item { Text("+ ${details.omittedRangeCount} faixas não exibidas") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

internal fun downloadSegmentDetails(
    item: DownloadItem,
    plan: Int?,
    live: DownloadRangeInspection.Sample?,
): DownloadSegmentDetailsPolicy.Details {
    val json = item.json
    val generation = item.generation
    val sourceGeneration = (json.opt("progressiveRangesGeneration") as? Number)?.toLong()
    val parts = json.optJSONArray("progressiveRanges")
    val saved = if (sourceGeneration != generation || parts == null ||
        parts.length() > DownloadSegmentDetailsPolicy.MAX_INPUT_RANGES) null else runCatching {
        List(parts.length()) {
            val part = parts.getJSONObject(it)
            DownloadSegmentDetailsPolicy.ByteRange(part.getLong("start"), part.getLong("end"))
        }
    }.getOrNull()
    val sample = live?.takeIf { it.lease.id == item.id && it.lease.generation == generation &&
        it.observed && item.state == "DOWNLOADING" }
    return DownloadSegmentDetailsPolicy.project(DownloadSegmentDetailsPolicy.Snapshot(
        currentGeneration = generation,
        metadataGeneration = generation,
        totalBytes = item.total.takeIf { it > 0 },
        observedBytes = (json.opt("bytes") as? Number)?.toLong(),
        observedBytesGeneration = generation,
        // The queue also writes zero when claiming a job, before measuring traffic.
        observedBytesPerSecond = (json.opt("speed") as? Number)?.toLong()?.takeIf { item.state == "DOWNLOADING" && it > 0L },
        observedRateGeneration = generation,
        committedRanges = saved,
        rangesGeneration = sourceGeneration,
        plannedConnections = plan?.takeUnless { json.optBoolean("hls") || json.optBoolean("adaptiveDash") },
        measuredConnections = sample?.active?.size,
        measuredConnectionsGeneration = sample?.lease?.generation,
    ))
}
