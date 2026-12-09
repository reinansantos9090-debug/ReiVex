package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun BrowserSiteAdExceptionSettings(
    currentOrigin: String?,
    exceptions: Set<String>,
    onChange: (String, Boolean) -> Unit,
    onClose: () -> Unit,
) {
    val currentAllowed = currentOrigin != null && currentOrigin in exceptions
    VexAlertDialog(
        onDismissRequest = onClose,
        title = { Text("Filtros de anúncios deste site") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Só no perfil atual: permite imagens, scripts e outras mídias quando o navegador identifica a origem do pedido. As regras visuais, pop-ups e proteções de segurança continuam ativas. A página não será recarregada.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (currentOrigin == null) {
                    Text("Uma origem HTTPS carregada é necessária para criar uma exceção.")
                } else {
                    Text(currentOrigin, style = MaterialTheme.typography.bodyMedium)
                    TextButton(
                        enabled = currentAllowed || exceptions.size < BrowserSiteAdExceptionPolicy.MAX_ORIGINS,
                        onClick = { onChange(currentOrigin, !currentAllowed) },
                    ) {
                        Text(if (currentAllowed) "Remover exceção deste site" else "Ignorar filtros de rede deste site")
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text("Exceções salvas neste perfil", style = MaterialTheme.typography.titleSmall)
                if (exceptions.isEmpty()) {
                    Text("Nenhuma exceção salva.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(exceptions.sorted(), key = { it }) { origin ->
                            TextButton(onClick = { onChange(origin, false) }) {
                                Text("Remover: $origin")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}
