package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DownloadNamingRuleSettings(onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var rules by remember { mutableStateOf<List<DownloadNamingRules.Rule>?>(null) }
    var readAttempt by remember { mutableIntStateOf(0) }
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(readAttempt) {
        error = null
        try {
            rules = DownloadNamingRulePreferences.read(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Não foi possível carregar as regras de nome."
        }
    }

    fun save(next: List<DownloadNamingRules.Rule>) {
        if (saving) return
        if (next.distinct().size != next.size) {
            error = "Essa regra já foi salva."
            return
        }
        saving = true
        error = null
        scope.launch {
            try {
                DownloadNamingRulePreferences.write(context, next)
                rules = next
                editingIndex = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível salvar as regras de nome."
            } finally { saving = false }
        }
    }

    val current = rules
    val index = editingIndex
    if (index != null && current != null) {
        DownloadNamingRuleEditor(current.getOrNull(index), saving, error, onBack = {
            if (!saving) {
                editingIndex = null
                error = null
            }
        }, onSave = { rule ->
            val updated = current.toMutableList()
            if (index == current.size) updated.add(rule) else updated[index] = rule
            save(updated)
        })
    } else VexAlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Regras de nome") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("A primeira regra compatível sugere um nome ao revisar um novo arquivo HTTP(S). Você escolhe se quer usá-lo.")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                when {
                    current == null && error == null -> CircularProgressIndicator(Modifier.size(24.dp))
                    current == null -> TextButton(onClick = { readAttempt++ }) { Text("Tentar de novo") }
                    current.isEmpty() -> Text("Nenhuma regra salva.")
                    else -> current.forEachIndexed { position, rule ->
                        HorizontalDivider()
                        val match = listOfNotNull(rule.host, rule.extension?.let { ".$it" }).joinToString(" · ")
                        Text("${position + 1}. $match", style = MaterialTheme.typography.titleMedium)
                        Text(rule.operation.describe(), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row {
                            TextButton(enabled = !saving, onClick = { error = null; editingIndex = position }) { Text("Editar") }
                            TextButton(enabled = !saving, onClick = { save(current.filterIndexed { i, _ -> i != position }) }) {
                                Text("Remover")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (current != null) TextButton(enabled = !saving && current.size < DownloadNamingRules.LIMIT, onClick = {
                error = null
                editingIndex = current.size
            }) { Text("Nova regra") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("Fechar") } },
    )
}

private enum class NamingAction(val label: String) {
    PREFIX("Prefixo"), SUFFIX("Sufixo"), REPLACE("Substituição");

    fun operation(text: String, replacement: String): DownloadRenameRule.Operation = when (this) {
        PREFIX -> DownloadRenameRule.Operation.Prefix(text)
        SUFFIX -> DownloadRenameRule.Operation.SuffixBeforeExtension(text)
        REPLACE -> DownloadRenameRule.Operation.ReplaceLiteral(text, replacement)
    }
}

private fun DownloadRenameRule.Operation.describe(): String = when (this) {
    is DownloadRenameRule.Operation.Prefix -> "Prefixo: $literal"
    is DownloadRenameRule.Operation.SuffixBeforeExtension -> "Sufixo: $literal"
    is DownloadRenameRule.Operation.ReplaceLiteral ->
        if (replacement.isEmpty()) "Remover “$find” do nome" else "Trocar “$find” por “$replacement”"
}

@Composable
private fun DownloadNamingRuleEditor(
    rule: DownloadNamingRules.Rule?,
    saving: Boolean,
    error: String?,
    onBack: () -> Unit,
    onSave: (DownloadNamingRules.Rule) -> Unit,
) {
    var host by remember { mutableStateOf(rule?.host.orEmpty()) }
    var extension by remember { mutableStateOf(rule?.extension.orEmpty()) }
    val existing = rule?.operation
    var action by remember { mutableStateOf(when (existing) {
        is DownloadRenameRule.Operation.ReplaceLiteral -> NamingAction.REPLACE
        is DownloadRenameRule.Operation.SuffixBeforeExtension -> NamingAction.SUFFIX
        else -> NamingAction.PREFIX
    }) }
    var literal by remember { mutableStateOf(when (existing) {
        is DownloadRenameRule.Operation.ReplaceLiteral -> existing.find
        is DownloadRenameRule.Operation.Prefix -> existing.literal
        is DownloadRenameRule.Operation.SuffixBeforeExtension -> existing.literal
        null -> ""
    }) }
    var replacement by remember { mutableStateOf((existing as? DownloadRenameRule.Operation.ReplaceLiteral)?.replacement.orEmpty()) }
    var actionMenu by remember { mutableStateOf(false) }
    val candidate = DownloadNamingRules.validated(host.trim().ifEmpty { null }, extension.trim().ifEmpty { null },
        action.operation(literal, replacement))

    VexAlertDialog(
        onDismissRequest = onBack,
        title = { Text(if (rule == null) "Nova regra de nome" else "Editar regra de nome") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Preencha o domínio exato, a extensão final ou ambos.")
                OutlinedTextField(host, { host = it.take(253) }, label = { Text("Domínio exato") },
                    placeholder = { Text("exemplo.com") }, singleLine = true, enabled = !saving)
                OutlinedTextField(extension, { extension = it.take(17) }, label = { Text("Extensão final") },
                    placeholder = { Text("pdf") }, singleLine = true, enabled = !saving)
                Box {
                    OutlinedButton(onClick = { actionMenu = true }, enabled = !saving) { Text("Ação: ${action.label}") }
                    DropdownMenu(expanded = actionMenu, onDismissRequest = { actionMenu = false }) {
                        NamingAction.entries.forEach { next ->
                            DropdownMenuItem(text = { Text(next.label) }, onClick = { action = next; actionMenu = false })
                        }
                    }
                }
                OutlinedTextField(literal, { literal = it.take(DownloadRenameRule.MAX_LITERAL_LENGTH) },
                    label = { Text(if (action == NamingAction.REPLACE) "Texto a localizar" else "Texto a inserir") },
                    singleLine = true, enabled = !saving)
                if (action == NamingAction.REPLACE) OutlinedTextField(replacement,
                    { replacement = it.take(DownloadRenameRule.MAX_LITERAL_LENGTH) },
                    label = { Text("Substituir por (opcional)") }, singleLine = true, enabled = !saving)
                if (candidate == null && literal.isNotEmpty()) Text("Confira o domínio, a extensão e o texto da regra.",
                    color = MaterialTheme.colorScheme.error)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = candidate != null && !saving, onClick = { candidate?.let(onSave) }) { Text("Salvar") } },
        dismissButton = { TextButton(enabled = !saving, onClick = onBack) { Text("Cancelar") } },
    )
}
