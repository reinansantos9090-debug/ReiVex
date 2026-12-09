package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun DownloadNumberedTemplateDialog(
    replacesDraft: Boolean,
    onReview: (NumberedDownloadResult.Ready) -> Unit,
    onClose: () -> Unit,
) {
    var template by remember { mutableStateOf("") }
    var start by remember { mutableStateOf("1") }
    var end by remember { mutableStateOf("") }
    var step by remember { mutableStateOf("1") }
    var width by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val numberKeyboard = KeyboardOptions(keyboardType = KeyboardType.Number)
    VexAlertDialog(
        onDismissRequest = onClose,
        title = { Text("Gerar links numerados") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Use {n} no lugar do número. Você vai revisar os links antes de adicionar à fila.")
                if (replacesDraft) Text("Continuar substitui a lista digitada.")
                OutlinedTextField(template, { template = it.take(DownloadNumberedTemplate.MAX_TEMPLATE_CHARS + 1); error = null },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Modelo HTTPS") },
                    placeholder = { Text("https://exemplo.com/arquivo-{n}.pdf") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(start, { start = it.take(10); error = null }, modifier = Modifier.weight(1f),
                        singleLine = true, label = { Text("Início") }, keyboardOptions = numberKeyboard)
                    OutlinedTextField(end, { end = it.take(10); error = null }, modifier = Modifier.weight(1f),
                        singleLine = true, label = { Text("Fim") }, keyboardOptions = numberKeyboard)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(step, { step = it.take(10); error = null }, modifier = Modifier.weight(1f),
                        singleLine = true, label = { Text("Passo") }, keyboardOptions = numberKeyboard)
                    OutlinedTextField(width, { width = it.take(2); error = null }, modifier = Modifier.weight(1f),
                        singleLine = true, label = { Text("Dígitos mín.") }, keyboardOptions = numberKeyboard)
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (val result = DownloadNumberedTemplate.generate(template, start, end, step, width)) {
                    is NumberedDownloadResult.Ready -> onReview(result)
                    is NumberedDownloadResult.Invalid -> error = result.message
                }
            }) { Text("Gerar e revisar") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}
