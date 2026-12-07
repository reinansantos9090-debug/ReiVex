package com.reivex.browser.torrent

import com.reivex.browser.ui.components.VexAlertDialog
import android.text.format.Formatter
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation

@Composable
internal fun TorrentPeersDialog(inspection: TorrentPeerInspection, job: TorrentJob, onDismiss: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val current by inspection.reviews.collectAsStateWithLifecycle()
    LaunchedEffect(inspection, job.id, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val lease = inspection.open(job.id)
            try { awaitCancellation() } finally { inspection.close(lease) }
        }
    }
    val review = current?.takeIf { it.lease.torrentId == job.id }
    val details = review?.result
    fun rate(value: Int?) = value?.let { Formatter.formatShortFileSize(context, it.toLong()) + "/s" }
    VexAlertDialog(
        shape = RoundedCornerShape(24.dp),
        onDismissRequest = onDismiss,
        title = { Text("Pares conectados") },
        text = {
            when {
                review?.error == true -> Text("O motor não conseguiu consultar os pares. Tentando novamente.")
                details == null -> Text("Aguardando o motor informar os pares…")
                details.rows.isEmpty() -> Text("Nenhum par conectado neste momento.")
                else -> LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(details.rows) { row ->
                        ListItem(
                            headlineContent = { Text(row.clientLabel.takeUnless { it == "Unknown client" } ?: "Cliente desconhecido") },
                            supportingContent = { Text(listOfNotNull(
                                rate(row.downloadBytesPerSecond)?.let { "Recebendo: $it" },
                                rate(row.uploadBytesPerSecond)?.let { "Enviando: $it" },
                                row.progress?.let { "${(it * 100).toInt()}% concluído" },
                            ).joinToString(" · ").ifBlank { "Sem medidas disponíveis." }) },
                        )
                    }
                    if (details.omittedCount > 0) item { Text("+ ${details.omittedCount} pares não exibidos") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}
