package com.reivex.browser.torrent

import com.reivex.browser.ui.components.VexAlertDialog
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun ConfirmTorrentCreation(
    document: TorrentCreationDocument,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val size = Formatter.formatShortFileSize(LocalContext.current, document.size)
    VexAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Criar torrent deste arquivo?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(document.name, maxLines = 3)
                Text(size, style = MaterialTheme.typography.bodySmall)
                Text("O ReiVex vai ler o arquivo para gerar os dados do torrent. Isso não publica nem começa a semear o arquivo.")
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Criar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
internal fun TorrentCreationResult(
    fileName: String,
    exporting: Boolean,
    notice: String?,
    onExport: () -> Unit,
    onShareMagnet: () -> Unit,
    onDismiss: () -> Unit,
) {
    VexAlertDialog(
        onDismissRequest = { if (!exporting) onDismiss() },
        title = { Text("Torrent criado") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(fileName, maxLines = 3)
                Text("O arquivo original não foi alterado nem semeado. Para outros baixarem, alguém precisa disponibilizá-lo em um cliente BitTorrent.")
                notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                TextButton(onClick = onShareMagnet, enabled = !exporting) { Text("Compartilhar link magnet") }
            }
        },
        confirmButton = { TextButton(onClick = onExport, enabled = !exporting) { Text(if (exporting) "Salvando…" else "Salvar .torrent") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !exporting) { Text("Fechar") } },
    )
}
