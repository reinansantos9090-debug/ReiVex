package com.reivex.browser.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal data class BrowserPopupOffer(
    val sourcePage: String, val sourceOrigin: String, val target: String, val targetOrigin: String,
)

@Composable
internal fun BrowserSitePopupSettings(
    current: String?, allowed: Set<String>, onClose: () -> Unit, onResetPage: () -> Unit,
    onChange: (String, Boolean) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Permissões de sites") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text("Pop-ups externos ficam bloqueados por padrão. Janelas sem interação continuam bloqueadas mesmo quando você permite um site.")
                }
                if (current != null && current !in allowed) item {
                    OutlinedButton(onClick = { onChange(current, true) }) {
                        Text("Permitir pop-ups de $current")
                    }
                }
                item {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text("Exceções salvas", style = MaterialTheme.typography.titleMedium)
                }
                if (allowed.isEmpty()) item {
                    Text("Nenhuma exceção salva.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(allowed.sorted(), key = { it }) { origin ->
                    TextButton(onClick = { onChange(origin, false) }) { Text("Revogar: $origin") }
                }
                if (current != null) item {
                    TextButton(onClick = onResetPage) { Text("Encerrar acessos desta página") }
                }
                item {
                    Text("Câmera, microfone e localização aproximada exigem confirmação. Envio de arquivos e notificações de sites não estão disponíveis no navegador integrado.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}
