package com.reivex.browser.offline

import com.reivex.browser.downloads.BrowserAuxiliaryDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

/** The supplied source is for display only; the browser looks up the ID again before navigating. */
@Composable
internal fun OfflineRefreshDialog(
    source: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    BrowserAuxiliaryDialog(
        onDismissRequest = onDismiss,
        title = { Text("Atualizar página salva?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("O ReiVex vai abrir a página na internet neste perfil. Você pode salvar uma nova versão depois que ela carregar.")
                Text(source, style = MaterialTheme.typography.bodySmall, maxLines = 4)
                Text("A cópia anterior e suas anotações serão mantidas.")
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Abrir página") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
internal fun OfflineVersionsDialog(
    selected: OfflinePage,
    versions: List<OfflinePage>,
    onSelect: (OfflinePage) -> Unit,
    onDismiss: () -> Unit,
) {
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val sorted = remember(versions) {
        versions.distinctBy(OfflinePage::id).sortedWith(
            compareByDescending<OfflinePage> { it.savedAt }.thenBy { it.id },
        )
    }
    BrowserAuxiliaryDialog(
        onDismissRequest = onDismiss,
        title = { Text("Versões salvas") },
        text = {
            if (sorted.isEmpty()) {
                Text("Nenhuma versão está disponível neste perfil.")
            } else LazyColumn(Modifier.heightIn(max = 300.dp)) {
                items(sorted, key = OfflinePage::id) { version ->
                    TextButton(onClick = { onSelect(version) }) {
                        val saved = dateFormat.format(Date(version.savedAt))
                        Text(if (version.id == selected.id) "$saved · Cópia selecionada" else saved)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}
