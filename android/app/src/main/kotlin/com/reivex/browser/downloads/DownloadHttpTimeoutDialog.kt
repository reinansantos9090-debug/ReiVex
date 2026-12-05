package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun DownloadHttpTimeoutDialog(
    item: DownloadItem,
    onDismiss: () -> Unit,
    onSave: (DownloadHttpTimeoutOverrides) -> Unit,
) {
    val initial = remember(item) { DownloadHttpTimeoutOverrides.readFrom(item.json) }
    var connect by remember(item) { mutableStateOf(initial.connectSeconds?.toString().orEmpty()) }
    var read by remember(item) { mutableStateOf(initial.readSeconds?.toString().orEmpty()) }
    fun usable(value: String) = value.isEmpty() ||
        value.toIntOrNull()?.let { it in MIN_DOWNLOAD_HTTP_TIMEOUT_SECONDS..MAX_DOWNLOAD_HTTP_TIMEOUT_SECONDS } == true
    val connectValid = usable(connect)
    val readValid = usable(read)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tempos limite deste download") },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Vale para este arquivo HTTP/HTTPS no próximo início, retomada ou tentativa. Deixe um campo vazio para usar o padrão.")
                DownloadTimeoutField(
                    label = "Para conectar (s)", placeholder = "Padrão: 20 s", value = connect,
                    valid = connectValid, onChange = { connect = it },
                )
                DownloadTimeoutField(
                    label = "Sem receber dados (s)", placeholder = "Padrão: 25 s", value = read,
                    valid = readValid, onChange = { read = it },
                )
                Text("A espera sem dados não é um limite para a duração total. A programação da fila e a espera informada pelo servidor não mudam.")
            }
        },
        confirmButton = {
            TextButton(enabled = connectValid && readValid, onClick = {
                onSave(DownloadHttpTimeoutOverrides(connect.toIntOrNull(), read.toIntOrNull()))
            }) { Text("Salvar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun DownloadTimeoutField(
    label: String,
    placeholder: String,
    value: String,
    valid: Boolean,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { updated ->
            if (updated.length <= 2 && updated.all { it in '0'..'9' }) onChange(updated)
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        supportingText = { Text("De 1 a 30 segundos") },
        isError = !valid,
    )
}
