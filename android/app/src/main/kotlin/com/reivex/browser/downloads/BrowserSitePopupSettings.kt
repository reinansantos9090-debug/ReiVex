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
            Column {
                Text("Pop-ups externos são bloqueados por padrão. Em sites confiáveis, você pode ativar uma exceção. Janelas sem interação continuam bloqueadas.")
                if (current != null && current !in allowed) TextButton(onClick = { onChange(current, true) }) {
                    Text("Permitir pop-ups de $current")
                }
                if (allowed.isNotEmpty()) LazyColumn(Modifier.heightIn(max = 220.dp)) {
                    items(allowed.sorted(), key = { it }) { origin ->
                        TextButton(onClick = { onChange(origin, false) }) { Text("Revogar: $origin") }
                    }
                }
                if (allowed.isEmpty()) Text("Nenhuma exceção salva.")
                if (current != null) TextButton(onClick = onResetPage) { Text("Encerrar acessos desta página") }
                Text("Câmera e microfone exigem confirmação. Localização, arquivos e notificações do site não são concedidos aqui.")
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}
