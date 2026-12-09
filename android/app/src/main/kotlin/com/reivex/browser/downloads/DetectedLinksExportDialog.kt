package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal enum class DetectedExportFormat(val mimeType: String, val filename: String) {
    TXT("text/plain", "links-reivex.txt"),
    CSV("text/csv", "links-reivex.csv"),
}

@Composable
internal fun DetectedLinksExportDialog(
    candidates: List<DetectedLinkExportCandidate>,
    onExport: (DetectedLinkExportPreview, DetectedExportFormat) -> Unit,
    onClose: () -> Unit,
) {
    val eligible = remember(candidates) {
        candidates.take(DetectedLinkExport.MAX_CANDIDATES).withIndex().filter { DetectedLinkExport.canExport(it.value) }
    }
    var selected by remember(candidates) { mutableStateOf<Set<Int>>(emptySet()) }
    val preview = remember(candidates, selected) { DetectedLinkExport.preview(candidates, selected) }
    VexAlertDialog(
        onDismissRequest = onClose,
        title = { Text("Exportar links detectados") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Marque os endereços que aparecerão no arquivo. Alguns links podem exigir acesso mesmo sem parâmetros.")
                val unsupported = candidates.size - eligible.size
                if (unsupported > 0) Text("$unsupported fora da lista: endereço temporário, restrito ou incompatível.",
                    style = MaterialTheme.typography.bodySmall)
                Text("${preview.items.size} para salvar", style = MaterialTheme.typography.labelLarge)
                if (preview.excludedCount > 0) Text("${preview.excludedCount} duplicados ou indisponíveis.")
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    itemsIndexed(eligible, key = { _, row -> row.index }) { _, row ->
                        fun toggle() {
                            selected = if (row.index in selected) selected - row.index else selected + row.index
                        }
                        Row(Modifier.fillMaxWidth().clickable(onClick = ::toggle).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = row.index in selected, onCheckedChange = { toggle() })
                            Text(row.value.url, modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onExport(preview, DetectedExportFormat.TXT) }, enabled = preview.canExport) { Text("Salvar TXT") } },
        dismissButton = {
            TextButton(onClick = { onExport(preview, DetectedExportFormat.CSV) }, enabled = preview.canExport) { Text("Salvar CSV") }
        },
    )
}
