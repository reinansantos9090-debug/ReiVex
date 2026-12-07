package com.reivex.browser.downloads

import androidx.compose.foundation.selection.selectableGroup
import com.reivex.browser.settings.SettingsRadioRow
import com.reivex.browser.ui.components.VexAlertDialog
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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

private const val RULE_MIB = 1_048_576L

@Composable
internal fun DownloadFolderRuleSettings(app: Context, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var rules by remember(app) { mutableStateOf<List<DownloadFolderRules.Entry>?>(null) }
    var folders by remember(app) { mutableStateOf<List<DownloadFolderRules.Folder>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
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
    VexAlertDialog(
        onDismissRequest = { if (!busy && !adding) onDismiss() },
        title = { Text("Regras de pasta") },
        text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("A primeira regra que combinar sugere a pasta no novo download. A escolha manual sempre vale.")
                if (folders.isEmpty() && rules != null) Text("Escolha antes uma pasta local na configuração de destino do ReiVex.")
                rules?.forEachIndexed { index, entry ->
                    val rule = entry.rule
                    val label = folders.firstOrNull { it.tree == entry.tree }?.label ?: "Pasta indisponível"
                    Text("${index + 1}. $label", style = MaterialTheme.typography.titleSmall)
                    Text(listOfNotNull(rule.exactHost, rule.extension?.let { ".$it" },
                        rule.minimumBytes?.let { "mín. ${it / RULE_MIB} MiB" },
                        rule.maximumBytes?.let { "máx. ${it / RULE_MIB} MiB" }).joinToString(" · "))
                    Row {
                        if (index > 0) TextButton(enabled = !busy, onClick = {
                            val current = rules ?: return@TextButton
                            val updated = current.toMutableList()
                            updated.removeAt(index)
                            updated.add(index - 1, entry)
                            save(updated)
                        }) { Text("Subir") }
                        TextButton(enabled = !busy, onClick = { save(rules.orEmpty().filterNot { it.rule.id == rule.id }) }) {
                            Text("Remover")
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = !busy && !adding && folders.isNotEmpty() &&
            rules?.size?.let { it < DownloadFolderRules.LIMIT } == true, onClick = { adding = true }) { Text("Adicionar") } },
        dismissButton = { TextButton(enabled = !busy && !adding, onClick = onDismiss) { Text("Fechar") } },
    )
    if (adding) AddFolderRuleDialog(folders, busy, onDismiss = { adding = false }) { entry ->
        save(rules.orEmpty() + entry)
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
    fun parseSize(value: String) = value.toLongOrNull()?.takeIf { it in 0L..1_000_000L }?.times(RULE_MIB)
    val entry = tree?.takeIf { (min.isBlank() || parseSize(min) != null) && (max.isBlank() || parseSize(max) != null) }?.let {
        DownloadFolderRules.entry(id, host.trim().takeIf(String::isNotBlank), extension.trim().takeIf(String::isNotBlank),
            parseSize(min), parseSize(max), it)
    }
    VexAlertDialog(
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
                Column(Modifier.selectableGroup()) {
                    folders.forEach { folder ->
                        SettingsRadioRow(folder.label, selected = tree == folder.tree, enabled = !busy) {
                            tree = folder.tree
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = entry != null && !busy, onClick = { entry?.let(onSave) }) { Text("Salvar") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancelar") } },
    )
}
