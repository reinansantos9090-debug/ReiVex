package com.reivex.browser.torrent

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun ConfirmTorrentCreation(
    document: TorrentCreationDocument,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val size = Formatter.formatShortFileSize(LocalContext.current, document.size)
    AlertDialog(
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
    AlertDialog(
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

@Composable
internal fun ConfirmMultipleTorrentCreation(
    documents: List<TorrentCreationDocument>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ConfirmTorrentCreationCollection(documents.map { it.name }, "Arquivos ReiVex", false, onConfirm, onDismiss)
}

@Composable
internal fun ConfirmTorrentCreationCollection(
    paths: List<String>,
    initialName: String,
    keepsFolders: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(paths, initialName) { mutableStateOf(initialName) }
    val validName = remember(name) { runCatching { TorrentCreateMetainfo.portableLeaf(name) }.getOrNull() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Criar torrent de ${paths.size} arquivos?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { if (it.length <= 240) name = it },
                    label = { Text("Pasta do torrent") }, singleLine = true, isError = validName == null,
                )
                LazyColumn(Modifier.heightIn(max = 125.dp)) {
                    items(paths) { Text(it, maxLines = 2) }
                }
                Text(if (keepsFolders) {
                    "A estrutura das subpastas será preservada. Criar o torrent não publica nem semeia os arquivos."
                } else {
                    "Os arquivos serão listados juntos, sem subpastas. Criar o torrent não publica nem semeia os arquivos."
                })
            }
        },
        confirmButton = { TextButton(onClick = { validName?.let(onConfirm) }, enabled = validName != null) { Text("Criar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
