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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation

@Composable
internal fun TorrentPieceAvailabilityDialog(
    inspection: TorrentPeerInspection,
    job: TorrentJob,
    onDismiss: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by inspection.reviews.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    LaunchedEffect(inspection, job.id, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val lease = inspection.open(job.id, includePieceAvailability = true)
            try { awaitCancellation() } finally { inspection.close(lease) }
        }
    }
    val review = current?.takeIf { it.lease.torrentId == job.id && it.lease.includePieceAvailability }
    val snapshot = review?.availability
    VexAlertDialog(
        shape = RoundedCornerShape(24.dp),
        onDismissRequest = onDismiss,
        title = { Text("Disponibilidade das peças") },
        text = {
            when {
                review?.error == true -> Text("Não foi possível consultar uma amostra confiável dos pares conectados.")
                snapshot == null -> Text("Aguardando uma amostra dos pares conectados…")
                snapshot === TorrentPieceAvailabilityPolicy.Snapshot.Unavailable && job.seedingNow ->
                    Text("O motor não acompanha essa contagem durante a semeadura. A disponibilidade fica indisponível, não zerada.")
                snapshot === TorrentPieceAvailabilityPolicy.Snapshot.Unavailable ->
                    Text("Disponibilidade indisponível agora. Isso não significa que nenhuma peça exista no conjunto completo de pares.")
                snapshot === TorrentPieceAvailabilityPolicy.Snapshot.TooLarge ->
                    Text("Este torrent tem peças demais para exibir esta distribuição.")
                snapshot is TorrentPieceAvailabilityPolicy.Snapshot.Measured -> Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("${snapshot.piecesAdvertised} de ${snapshot.totalPieces} peças anunciadas na amostra de ${snapshot.connectedPeers} pares conectados")
                    Text("Maior contagem observada: ${snapshot.maxPeerCopies} pares anunciando a mesma peça.")
                    TorrentPieceAvailabilityGraph(snapshot)
                    Text(
                        "Cada barra resume uma faixa e mostra a proporção de peças anunciadas por pelo menos um par. Os dados incluem apenas pares conectados a este aparelho, não todos os participantes do torrent.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

@Composable
private fun TorrentPieceAvailabilityGraph(snapshot: TorrentPieceAvailabilityPolicy.Snapshot.Measured) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val advertised = MaterialTheme.colorScheme.onSurface
    val description = snapshot.buckets.mapIndexed { index, bucket ->
        "Faixa ${index + 1}: ${bucket.piecesAdvertised} de ${bucket.totalPieces} peças anunciadas; " +
            "${bucket.minPeerCopies} a ${bucket.maxPeerCopies} pares por peça"
    }.joinToString(". ")
    Canvas(
        Modifier.fillMaxWidth().height(32.dp).semantics { contentDescription = description },
    ) {
        val step = size.width / snapshot.buckets.size
        val barWidth = step - minOf(1.dp.toPx(), step / 3f)
        snapshot.buckets.forEachIndexed { index, bucket ->
            val coverage = bucket.piecesAdvertised.toFloat() / bucket.totalPieces
            val x = index * step
            val height = size.height * coverage
            drawRect(track, Offset(x, 0f), Size(barWidth, size.height))
            if (height > 0f) drawRect(advertised, Offset(x, size.height - height), Size(barWidth, height))
        }
    }
}
