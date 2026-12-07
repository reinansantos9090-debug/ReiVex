package com.reivex.browser.downloads

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private enum class FilenameRuleKind(val label: String) {
    PREFIX("Prefixo"), SUFFIX("Sufixo"), REPLACE("Trocar texto"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadFilenameRuleDialog(
    originalName: String,
    onUseName: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var kind by remember { mutableStateOf(FilenameRuleKind.PREFIX) }
    var value by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    val operation = when (kind) {
        FilenameRuleKind.PREFIX -> DownloadRenameRule.Operation.Prefix(value)
        FilenameRuleKind.SUFFIX -> DownloadRenameRule.Operation.SuffixBeforeExtension(value)
        FilenameRuleKind.REPLACE -> DownloadRenameRule.Operation.ReplaceLiteral(value, replacement)
    }
    val preview = DownloadRenameRule.preview(originalName, enabled = true, operation = operation)
    VexAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ajustar nome com uma regra") },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilenameRuleKind.entries.forEach { option ->
                        FilterChip(selected = kind == option, onClick = { kind = option },
                            label = { Text(option.label) })
                    }
                }
                OutlinedTextField(value, { value = it.take(DownloadRenameRule.MAX_LITERAL_LENGTH) },
                    label = { Text(if (kind == FilenameRuleKind.REPLACE) "Texto a procurar" else kind.label) }, singleLine = true)
                if (kind == FilenameRuleKind.REPLACE) OutlinedTextField(
                    replacement, { replacement = it.take(DownloadRenameRule.MAX_LITERAL_LENGTH) },
                    label = { Text("Substituir por") }, singleLine = true,
                )
                Text("Nome atual: $originalName")
                val message = when (preview.status) {
                    DownloadRenameRule.Status.READY -> "Novo nome: ${preview.proposedFilename}"
                    DownloadRenameRule.Status.NOT_APPLICABLE -> "O texto não foi encontrado no nome."
                    DownloadRenameRule.Status.UNCHANGED -> "A regra não muda este nome."
                    DownloadRenameRule.Status.TOO_LONG -> "O novo nome é longo demais."
                    DownloadRenameRule.Status.INVALID_FILENAME -> "O nome atual não é compatível com esta regra."
                    DownloadRenameRule.Status.INVALID_RULE -> if (value.isBlank()) "Digite o texto da regra." else "Use texto simples, sem barras ou caracteres inválidos."
                    DownloadRenameRule.Status.DISABLED -> "Nenhuma regra selecionada."
                }
                Text(message, style = MaterialTheme.typography.bodyMedium)
                Text("A extensão é mantida. Isso altera o nome deste novo download, não arquivos que já existem.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = preview.status == DownloadRenameRule.Status.READY, onClick = {
            DownloadRenameRule.confirmedFilename(preview, explicitlyConfirmed = true, eligibleNewItem = true)?.let(onUseName)
        }) { Text("Usar este nome") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
