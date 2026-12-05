package com.reivex.browser.downloads

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

@Composable
internal fun BrowserConnectionDetailsDialog(details: BrowserConnectionDetails, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Informações da conexão") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(details.origin, style = MaterialTheme.typography.bodyMedium)
                if (!details.encrypted) {
                    Text("Esta conexão usa HTTP e não é criptografada.")
                } else {
                    Text("Endereço HTTPS. Isso não garante que o conteúdo do site seja confiável.")
                    if (!details.certificateAvailable) Text("O WebView não disponibilizou os dados do certificado.")
                    details.subject?.let { Text("Titular: $it") }
                    details.issuer?.let { Text("Emissor: $it") }
                    details.validFrom?.let { Text("Válido a partir de: $it") }
                    details.validUntil?.let { Text("Válido até: $it") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}
