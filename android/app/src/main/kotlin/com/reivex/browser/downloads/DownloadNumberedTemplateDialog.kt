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
    onReview: (DownloadTemplatePlan) -> Unit,
    onClose: () -> Unit,
) {
    var template by remember { mutableStateOf("") }
    val ranges = remember { mutableStateMapOf<String, DownloadTemplateRange>() }
    val markers = remember(template) { DownloadNumberedTemplate.markers(template).ifEmpty { listOf("n") } }
    var error by remember { mutableStateOf<String?>(null) }
    val numberKeyboard = KeyboardOptions(keyboardType = KeyboardType.Number)
    VexAlertDialog(
        onDismissRequest = onClose,
        title = { Text("Gerar links por modelo") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Use {n} para um intervalo ou {n1} até {n8} para combinar intervalos com números ou letras. " +
                    "Cada marcador numerado repetido usa o mesmo valor. Revise antes de adicionar à fila.")
                Text("Exemplo: /parte-{n1}/ep-{n2}.mp4, com A–C e 1–3, gera nove links.",
                    style = MaterialTheme.typography.bodySmall)
                if (replacesDraft) Text("Continuar substitui a lista digitada.")
                OutlinedTextField(template, { template = it.take(DownloadNumberedTemplate.MAX_TEMPLATE_CHARS + 1); error = null },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Modelo HTTPS") },
                    placeholder = { Text("https://exemplo.com/arquivo-{n}.pdf") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                markers.forEach { marker ->
                    val range = ranges[marker] ?: DownloadTemplateRange()
                    fun update(next: DownloadTemplateRange) {
                        ranges[marker] = next
                        error = null
                    }
                    if (markers.size > 1 || marker != "n") {
                        Text("Intervalo {$marker}", style = MaterialTheme.typography.titleSmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(range.start, { update(range.copy(start = it.take(10))) },
                            modifier = Modifier.weight(1f), singleLine = true, label = { Text("Início") })
                        OutlinedTextField(range.end, { update(range.copy(end = it.take(10))) },
                            modifier = Modifier.weight(1f), singleLine = true, label = { Text("Fim") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(range.step, { update(range.copy(step = it.take(10))) },
                            modifier = Modifier.weight(1f), singleLine = true, label = { Text("Passo") },
                            keyboardOptions = numberKeyboard)
                        OutlinedTextField(range.padding, { update(range.copy(padding = it.take(2))) },
                            modifier = Modifier.weight(1f), singleLine = true, label = { Text("Dígitos mín.") },
                            keyboardOptions = numberKeyboard)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                when (val result = DownloadNumberedTemplate.prepare(template, markers.associateWith { ranges[it] ?: DownloadTemplateRange() })) {
                    is DownloadTemplatePreparation.Ready -> onReview(result.plan)
                    is DownloadTemplatePreparation.Invalid -> error = result.message
                }
            }) { Text("Gerar e revisar") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}
