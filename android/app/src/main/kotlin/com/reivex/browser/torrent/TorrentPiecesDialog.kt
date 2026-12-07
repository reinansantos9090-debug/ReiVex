package com.reivex.browser.torrent

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation

@Composable
internal fun TorrentPiecesDialog(inspection: TorrentPieceInspection, job: TorrentJob, onDismiss: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val review by inspection.reviews.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    LaunchedEffect(inspection, job.id, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val lease = inspection.open(job.id)
            try { awaitCancellation() } finally { inspection.close(lease) }
        }
    }
    val snapshot = review?.takeIf { it.lease.torrentId == job.id }?.snapshot
    VexAlertDialog(
        shape = RoundedCornerShape(24.dp),
        onDismissRequest = onDismiss,
        title = { Text("Peças verificadas") },
        text = {
            when (snapshot) {
                null -> Text("Aguardando os dados do torrent…")
                TorrentPieceGraphPolicy.Snapshot.Unavailable -> Text("O motor não informou o estado das peças neste momento.")
                TorrentPieceGraphPolicy.Snapshot.TooLarge -> Text("Este torrent tem peças demais para exibir o gráfico.")
                is TorrentPieceGraphPolicy.Snapshot.Measured -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${snapshot.verified} de ${snapshot.total} peças verificadas")
                    TorrentPieceGraph(snapshot)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

@Composable
private fun TorrentPieceGraph(snapshot: TorrentPieceGraphPolicy.Snapshot.Measured) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val verified = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(28.dp)) {
        val step = size.width / snapshot.buckets.size
        val barWidth = step - minOf(1.dp.toPx(), step / 3f)
        snapshot.buckets.forEachIndexed { index, bucket ->
            val x = index * step
            val height = size.height * bucket.verified / bucket.total
            drawRect(track, Offset(x, 0f), Size(barWidth, size.height))
            if (height > 0f) drawRect(verified, Offset(x, size.height - height), Size(barWidth, height))
        }
    }
}
