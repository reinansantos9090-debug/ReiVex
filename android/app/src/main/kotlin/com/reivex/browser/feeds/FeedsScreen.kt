package com.reivex.browser.feeds

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Dedicated settings destination for user-added RSS/Atom sources and the review-only item inbox. */
@Composable
fun FeedsScreen(
    onBack: () -> Unit,
    onQueueDownload: (title: String, url: String, mimeType: String?) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val repository = remember(context) { FeedRepository.get(context) }
    val scope = rememberCoroutineScope()
    val sources by repository.sources.collectAsState()
    val inbox by repository.inbox.collectAsState()
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var addDialog by remember { mutableStateOf(false) }
    var filterSource by remember { mutableStateOf<FeedSource?>(null) }
    var periodic by remember { mutableStateOf(repository.periodicSyncEnabled()) }

    LaunchedEffect(repository) {
        repository.load()
        loaded = true
    }
    fun runTask(block: suspend () -> Unit) {
        scope.launch {
            busy = true
            message = null
            try { block() } catch (error: Exception) { message = error.message ?: "Não foi possível atualizar os feeds." }
            finally { busy = false }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Voltar") }
            Text("Feeds RSS / Atom", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            IconButton(enabled = sources.isNotEmpty() && !busy, onClick = { runTask { repository.syncAll(); message = "Feeds consultados." } }) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Atualizar feeds")
            }
            IconButton(onClick = { addDialog = true }) { Icon(Icons.Outlined.Add, contentDescription = "Adicionar feed") }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Adicione apenas fontes escolhidas por você. Itens novos aparecem para revisão; nenhum arquivo é baixado automaticamente.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (message != null) Text(message!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Atualização periódica", style = MaterialTheme.typography.titleSmall)
                    Text("Verifica fontes a cada 6 horas quando há rede. Não inicia downloads.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = periodic, onCheckedChange = { enabled ->
                    periodic = enabled
                    runTask { repository.setPeriodicSync(enabled) }
                })
            }
            HorizontalDivider()
            Text("Fontes (${sources.size})", style = MaterialTheme.typography.titleMedium)
            if (sources.isEmpty()) Text("Nenhuma fonte adicionada. Use + para informar o endereço RSS ou Atom.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            sources.forEach { source ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(source.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(source.url, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = source.enabled, onCheckedChange = { enabled -> runTask { repository.setSourceEnabled(source.id, enabled) } })
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(enabled = !busy, onClick = { runTask { val found = repository.sync(source.id); message = "$found item(ns) novo(s) para revisar." } }) {
                                Icon(Icons.Outlined.Refresh, null); Spacer(Modifier.width(6.dp)); Text("Atualizar")
                            }
                            OutlinedButton(onClick = { filterSource = source }) {
                                Icon(Icons.Outlined.FilterList, null); Spacer(Modifier.width(6.dp)); Text("Filtros")
                            }
                            IconButton(onClick = { runTask { repository.removeSource(source.id) } }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Remover fonte")
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Text("Caixa de revisão (${inbox.count { !it.reviewed }})", style = MaterialTheme.typography.titleMedium)
            if (inbox.isEmpty()) Text("Ainda não há itens. Atualize uma fonte para consultar as publicações.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            inbox.forEach { entry ->
                ElevatedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text(entry.title, style = MaterialTheme.typography.titleSmall)
                        Text(entry.sourceTitle + (entry.publishedAt?.let { " · $it" } ?: ""), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (entry.summary.isNotBlank()) Text(entry.summary, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        val enclosure = entry.enclosureUrl
                        if (enclosure != null) {
                            OutlinedButton(onClick = { onQueueDownload(entry.title, enclosure, entry.enclosureMime) }) {
                                Icon(Icons.Outlined.Download, null); Spacer(Modifier.width(6.dp)); Text("Revisar e enviar ao gerenciador")
                            }
                        } else Text("Sem anexo de download reconhecido.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = { runTask { repository.markReviewed(entry.id, !entry.reviewed) } }) {
                            Text(if (entry.reviewed) "Marcar como não revisado" else "Marcar como revisado")
                        }
                    }
                }
            }
            if (inbox.isNotEmpty()) TextButton(onClick = { runTask { repository.clearInbox() } }) { Text("Limpar caixa de revisão") }
        }
    }

    if (addDialog) AddFeedDialog(
        onDismiss = { addDialog = false },
        onAdd = { title, url -> runTask { val source = repository.addSource(title, url); addDialog = false; repository.sync(source.id) } },
    )
    filterSource?.let { source ->
        FeedRulesDialog(source = source, repository = repository, onDismiss = { filterSource = null }, onSave = { rules ->
            runTask { repository.saveRules(source.id, rules); filterSource = null }
        })
    }
    if (busy) AlertDialog(onDismissRequest = {}, title = { Text("Aguarde") }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
}

@Composable
private fun AddFeedDialog(onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Adicionar fonte RSS / Atom") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(title, { title = it.take(100) }, label = { Text("Nome (opcional)") }, singleLine = true)
            OutlinedTextField(url, { url = it.take(2_048) }, label = { Text("Endereço HTTP(S) do feed") }, singleLine = true)
        } },
        confirmButton = { TextButton(enabled = url.isNotBlank(), onClick = { onAdd(title, url) }) { Text("Adicionar e consultar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
}

@Composable
private fun FeedRulesDialog(source: FeedSource, repository: FeedRepository, onDismiss: () -> Unit, onSave: (FeedRules) -> Unit) {
    var includes by remember(source.id) { mutableStateOf("") }
    var excludes by remember(source.id) { mutableStateOf("") }
    LaunchedEffect(source.id) {
        val rules = repository.rules(source.id)
        includes = rules.includeTerms.joinToString("\n")
        excludes = rules.excludeTerms.joinToString("\n")
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Filtros de ${source.title}") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Filtros atuam no título e resumo; exclusões têm prioridade. Separe termos por linha.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(includes, { includes = it.take(1_600) }, label = { Text("Incluir termos (opcional)") }, minLines = 2)
            OutlinedTextField(excludes, { excludes = it.take(1_600) }, label = { Text("Excluir termos") }, minLines = 2)
        } },
        confirmButton = { TextButton(onClick = { onSave(FeedRules(includes.lines(), excludes.lines())) }) { Text("Salvar filtros") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
}
