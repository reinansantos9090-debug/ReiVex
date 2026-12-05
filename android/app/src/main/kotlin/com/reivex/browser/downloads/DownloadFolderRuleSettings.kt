package com.reivex.browser.downloads

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID
import com.reivex.browser.downloads.DownloadDestinationRulePolicy.Priority

private const val RULE_MIB = 1_048_576L

@Composable
internal fun DownloadFolderRuleSettings(app: Context, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var rules by remember(app) { mutableStateOf<List<DownloadFolderRules.Entry>?>(null) }
    var folders by remember(app) { mutableStateOf<List<DownloadFolderRules.Folder>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var editingPriorityId by remember { mutableStateOf<String?>(null) }
    val editingPriority = rules?.firstOrNull { it.rule.id == editingPriorityId }
    LaunchedEffect(app) {
        try {
            rules = DownloadFolderRules.read(app).entries
            folders = DownloadFolderRules.folders(app)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Não foi possível carregar as regras."
        }
    }
    fun save(next: List<DownloadFolderRules.Entry>) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                DownloadFolderRules.write(app, next)
                rules = next
                adding = false
                editingPriorityId = null
                error = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível gravar as regras de pasta."
            } finally {
                busy = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy && !adding && editingPriority == null) onDismiss() },
        title = { Text("Regras de pasta") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("A primeira regra que combinar sugere a pasta e, se configurada, a prioridade. Uma escolha manual de pasta ignora a regra.")
                if (folders.isEmpty() && rules != null) Text("Escolha antes uma pasta local na configuração de destino do ReiVex.")
                rules?.forEachIndexed { index, entry ->
                    val rule = entry.rule
                    val label = folders.firstOrNull { it.tree == entry.tree }?.label ?: "Pasta indisponível"
                    Text("${index + 1}. $label", style = MaterialTheme.typography.titleSmall)
                    Text(listOfNotNull(rule.exactHost, rule.extension?.let { ".$it" },
                        rule.minimumBytes?.let { "mín. ${it / RULE_MIB} MiB" },
                        rule.maximumBytes?.let { "máx. ${it / RULE_MIB} MiB" },
                        rule.priority?.let { "Prioridade: ${priorityLabel(it)}" }).joinToString(" · "))
                    FolderRuleActions {
                        if (index > 0) TextButton(enabled = !busy, onClick = {
                            val current = rules ?: return@TextButton
                            val updated = current.toMutableList()
                            updated.removeAt(index)
                            updated.add(index - 1, entry)
                            save(updated)
                        }) { Text("Subir") }
                        TextButton(enabled = !busy, onClick = { editingPriorityId = rule.id }) {
                            Text("Editar prioridade")
                        }
                        TextButton(enabled = !busy, onClick = { save(rules.orEmpty().filterNot { it.rule.id == rule.id }) }) {
                            Text("Remover")
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = !busy && !adding && editingPriority == null && folders.isNotEmpty() &&
            rules?.size?.let { it < DownloadFolderRules.LIMIT } == true, onClick = { adding = true }) { Text("Adicionar") } },
        dismissButton = { TextButton(enabled = !busy && !adding && editingPriority == null, onClick = onDismiss) { Text("Fechar") } },
    )
    if (adding) AddFolderRuleDialog(folders, busy, onDismiss = { adding = false }) { entry ->
        save(rules.orEmpty() + entry)
    }
    if (editingPriority != null) {
        EditFolderPriorityDialog(editingPriority, busy, onDismiss = { editingPriorityId = null }) { priority ->
            save(rules.orEmpty().map { entry ->
                if (entry.rule.id == editingPriority.rule.id) entry.copy(rule = entry.rule.copy(priority = priority)) else entry
            })
        }
    }
}

@Composable
private fun AddFolderRuleDialog(
    folders: List<DownloadFolderRules.Folder>, busy: Boolean, onDismiss: () -> Unit,
    onSave: (DownloadFolderRules.Entry) -> Unit,
) {
    val id = remember { UUID.randomUUID().toString() }
    var host by remember { mutableStateOf("") }
    var extension by remember { mutableStateOf("") }
    var min by remember { mutableStateOf("") }
    var max by remember { mutableStateOf("") }
    var tree by remember { mutableStateOf<String?>(null) }
    var priority by remember { mutableStateOf<Priority?>(null) }
    fun parseSize(value: String) = value.toLongOrNull()?.takeIf { it in 0L..1_000_000L }?.times(RULE_MIB)
    val entry = tree?.takeIf { (min.isBlank() || parseSize(min) != null) && (max.isBlank() || parseSize(max) != null) }?.let {
        DownloadFolderRules.entry(id, host.trim().takeIf(String::isNotBlank), extension.trim().takeIf(String::isNotBlank),
            parseSize(min), parseSize(max), it, priority)
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Nova regra de pasta") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Preencha ao menos um critério. Se preencher mais de um, todos precisam combinar.")
                OutlinedTextField(host, { host = it.take(253) }, label = { Text("Domínio exato") }, singleLine = true, enabled = !busy)
                OutlinedTextField(extension, { extension = it.take(17) }, label = { Text("Extensão (ex.: mp4)") }, singleLine = true, enabled = !busy)
                OutlinedTextField(min, { min = it.filter(Char::isDigit).take(7) }, label = { Text("Mínimo (MiB)") }, singleLine = true, enabled = !busy)
                OutlinedTextField(max, { max = it.filter(Char::isDigit).take(7) }, label = { Text("Máximo (MiB)") }, singleLine = true, enabled = !busy)
                Text("Pasta autorizada", style = MaterialTheme.typography.titleSmall)
                folders.forEach { folder ->
                    TextButton(enabled = !busy, onClick = { tree = folder.tree }) {
                        Text(if (tree == folder.tree) "✓ ${folder.label}" else folder.label)
                    }
                }
                FolderRulePriorityPicker(priority, enabled = !busy, onSelect = { priority = it })
            }
        },
        confirmButton = { TextButton(enabled = entry != null && !busy, onClick = { entry?.let(onSave) }) { Text("Salvar") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancelar") } },
    )
}

private fun priorityLabel(priority: Priority?): String = when (priority) {
    Priority.HIGH -> "Alta"
    Priority.NORMAL -> "Normal"
    null -> "Padrão"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FolderRuleActions(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
private fun FolderRulePriorityPicker(priority: Priority?, enabled: Boolean, onSelect: (Priority?) -> Unit) {
    Column {
        Text("Prioridade na fila", style = MaterialTheme.typography.titleSmall)
        Text("Só vale ao criar um download pela regra. Não altera tarefas que já estão na fila.",
            style = MaterialTheme.typography.bodySmall)
        FolderRuleActions {
            listOf(null, Priority.NORMAL, Priority.HIGH).forEach { option ->
                FilterChip(enabled = enabled, selected = option == priority, onClick = { onSelect(option) },
                    label = { Text(priorityLabel(option)) })
            }
        }
    }
}

@Composable
private fun EditFolderPriorityDialog(
    entry: DownloadFolderRules.Entry, busy: Boolean, onDismiss: () -> Unit, onSave: (Priority?) -> Unit,
) {
    var priority by remember(entry.rule.id) { mutableStateOf(entry.rule.priority) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() }, title = { Text("Editar prioridade da regra") },
        text = { FolderRulePriorityPicker(priority, enabled = !busy, onSelect = { priority = it }) },
        confirmButton = { TextButton(enabled = !busy, onClick = { onSave(priority) }) { Text("Salvar") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancelar") } },
    )
}
