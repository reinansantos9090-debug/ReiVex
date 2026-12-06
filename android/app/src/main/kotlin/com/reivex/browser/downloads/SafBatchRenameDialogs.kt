package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private enum class SafRenameRuleChoice(val label: String) {
    PREFIX("Adicionar no início"),
    SUFFIX("Adicionar no fim do nome"),
    REPLACE("Substituir trecho"),
}

@Composable
internal fun SafBatchRenameRuleDialog(onDismiss: () -> Unit, onPreview: (DownloadRenameRule.Operation) -> Unit) {
    var rule by remember { mutableStateOf(SafRenameRuleChoice.PREFIX) }
    var choose by remember { mutableStateOf(false) }
    var find by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Renomear arquivos selecionados") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Só arquivos de downloads concluídos e identificados nesta pasta. A extensão não muda.")
                TextButton(onClick = { choose = true }) { Text(rule.label) }
                DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                    SafRenameRuleChoice.entries.forEach { option ->
                        DropdownMenuItem(text = { Text(option.label) }, onClick = { choose = false; rule = option })
                    }
                }
                OutlinedTextField(value = find, onValueChange = { find = it.take(DownloadRenameRule.MAX_LITERAL_LENGTH) },
                    label = { Text(if (rule == SafRenameRuleChoice.REPLACE) "Trecho atual" else "Texto a adicionar") },
                    singleLine = true)
                if (rule == SafRenameRuleChoice.REPLACE) {
                    OutlinedTextField(value = replacement,
                        onValueChange = { replacement = it.take(DownloadRenameRule.MAX_LITERAL_LENGTH) },
                        label = { Text("Substituir por (opcional)") }, singleLine = true)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = find.isNotEmpty(), onClick = {
                onPreview(when (rule) {
                    SafRenameRuleChoice.PREFIX -> DownloadRenameRule.Operation.Prefix(find)
                    SafRenameRuleChoice.SUFFIX -> DownloadRenameRule.Operation.SuffixBeforeExtension(find)
                    SafRenameRuleChoice.REPLACE -> DownloadRenameRule.Operation.ReplaceLiteral(find, replacement)
                })
            }) { Text("Ver prévia") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
internal fun SafBatchRenameConfirmDialog(plan: SafBatchRenamePlan, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Conferir novos nomes") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Serão alterados até ${plan.targets.size} arquivos. O lote para no primeiro imprevisto, sem desfazer os anteriores.")
                LazyColumn(Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(plan.previews) { item ->
                        Column {
                            Text(item.before, style = MaterialTheme.typography.titleSmall)
                            Text(item.reason ?: "Novo nome: ${item.after}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = plan.targets.isNotEmpty(), onClick = onConfirm) { Text("Confirmar renomeação") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
