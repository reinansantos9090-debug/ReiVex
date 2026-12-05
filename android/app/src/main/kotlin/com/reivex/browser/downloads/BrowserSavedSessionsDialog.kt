package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun BrowserSavedSessionsDialog(
    sessions: List<BrowserSavedSession>,
    pages: List<BrowserSavedSessionPage>,
    tabCount: Int,
    onChange: (List<BrowserSavedSession>) -> Boolean,
    onRestore: (BrowserSavedSession) -> Boolean,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf<BrowserSavedSession?>(null) }
    var remove by remember { mutableStateOf<BrowserSavedSession?>(null) }
    var restore by remember { mutableStateOf<BrowserSavedSession?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val preview = remember(name, pages) { BrowserSavedSessionPolicy.prepareSave(name, pages) }
    fun save(session: BrowserSavedSession, replaceExisting: Boolean) {
        val updated = BrowserSavedSessionPolicy.upsert(sessions, session, replaceExisting)
        feedback = if (updated == null) "Limite de sessões salvas atingido."
        else if (onChange(updated)) { name = ""; "Sessão salva neste perfil." }
        else "Não foi possível salvar a sessão."
    }
    val pending = replace ?: remove ?: restore
    if (pending != null) {
        val opening = restore != null
        val deleting = remove != null
        AlertDialog(
            onDismissRequest = { replace = null; remove = null; restore = null },
            title = { Text(when { opening -> "Abrir sessão?"; deleting -> "Excluir sessão salva?"; else -> "Substituir sessão?" }) },
            text = { Text(when {
                opening -> "As guias serão adicionadas em segundo plano. As guias abertas serão mantidas."
                deleting -> "As guias que já estiverem abertas não serão fechadas."
                else -> "A lista de endereços de “${pending.name}” será atualizada."
            }) },
            confirmButton = { TextButton(onClick = {
                replace = null; remove = null; restore = null
                when {
                    opening -> if (onRestore(pending)) onDismiss() else {
                        feedback = "Não foi possível abrir todas as guias. Confira o espaço disponível."
                    }
                    deleting -> if (!onChange(sessions.filterNot { it == pending })) {
                        feedback = "Não foi possível excluir a sessão."
                    }
                    else -> save(pending, true)
                }
            }) { Text(if (opening) "Abrir" else if (deleting) "Excluir" else "Substituir") } },
            dismissButton = { TextButton(onClick = { replace = null; remove = null; restore = null }) { Text("Cancelar") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sessões de guias") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Salva apenas endereços HTTPS compatíveis neste perfil, sem cookies, formulários ou histórico. Evite incluir páginas com endereços confidenciais.")
                OutlinedTextField(value = name, onValueChange = {
                    name = it.take(BrowserSavedSessionPolicy.MAX_NAME_LENGTH); feedback = null
                }, label = { Text("Nome da sessão") }, singleLine = true)
                if (preview != null) Text("${preview.session.addresses.size} para salvar · ${preview.excludedCount} ignoradas")
                else if (name.isNotBlank()) Text("Nenhuma guia compatível para salvar ou nome inválido.")
                feedback?.let { Text(it) }
                sessions.forEach { session ->
                    val allowed = BrowserSavedSessionPolicy.previewRestore(session, tabCount).canRestore
                    Text(session.name, style = MaterialTheme.typography.titleSmall)
                    Text("${session.addresses.size} guias" + if (allowed) "" else " · Espaço insuficiente")
                    TextButton(onClick = { restore = session }, enabled = allowed) { Text("Abrir guias") }
                    TextButton(onClick = { remove = session }) { Text("Excluir sessão") }
                }
            }
        },
        confirmButton = { TextButton(enabled = preview != null, onClick = {
            preview?.session?.let { session ->
                if (sessions.any { it.name.equals(session.name, ignoreCase = true) }) replace = session
                else save(session, false)
            }
        }) { Text("Salvar guias") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}
