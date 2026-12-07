package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
internal fun BrowserHomePreferencesDialog(current: String?, onDismiss: () -> Unit, onSave: (String?) -> Unit) {
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    var address by remember(current) { mutableStateOf(current.orEmpty()) }
    var invalid by remember { mutableStateOf(false) }
    BrowserAuxiliaryDialog(
        onDismissRequest = onDismiss,
        title = { Text("Página inicial do navegador") },
        text = {
            Column {
                Text("O botão Início e novas guias abrem este endereço quando configurado. As ferramentas do ReiVex continuam no menu do navegador.")
                OutlinedTextField(address, { address = it.take(2048); invalid = false }, singleLine = true,
                    label = { Text("Endereço HTTPS") }, isError = invalid,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                        focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        cursorColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    supportingText = { if (invalid) Text("Informe um endereço HTTPS completo, sem parâmetros, fragmento ou credenciais.") })
                TextButton(onClick = { onSave(null) }, colors = actionColors) { Text("Usar página de ferramentas do ReiVex") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val url = BrowserNavigationUxPolicy.homePage(address)
                if (url == null) invalid = true else onSave(url)
            }, colors = actionColors) { Text("Salvar endereço") }
        },
        dismissButton = { TextButton(onClick = onDismiss, colors = actionColors) { Text("Cancelar") } },
    )
}
