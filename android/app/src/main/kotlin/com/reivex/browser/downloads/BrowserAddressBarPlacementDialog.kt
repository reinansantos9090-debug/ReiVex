package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun BrowserAddressBarPlacementDialog(
    placement: BrowserAddressBarPlacement,
    onSelect: (BrowserAddressBarPlacement) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Posição da barra de endereço") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Escolha onde a barra aparece no navegador normal. A alteração vale para este perfil.",
                    style = MaterialTheme.typography.bodyMedium)
                BrowserAddressBarPlacement.entries.forEach { option ->
                    val label = if (option == BrowserAddressBarPlacement.TOP) "Parte superior" else "Parte inferior"
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = placement == option, onClick = { onSelect(option) })
                        TextButton(onClick = { onSelect(option) }) { Text(label) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}
