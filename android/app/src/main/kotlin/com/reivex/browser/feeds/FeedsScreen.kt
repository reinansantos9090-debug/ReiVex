package com.reivex.browser.feeds

import com.reivex.browser.ui.components.VexTonalPanel
import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.layout.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import com.reivex.browser.ui.components.VexToggle
import com.reivex.browser.ui.components.VexEmptyState

/** Dedicated settings destination for user-added RSS/Atom sources and the review-only item inbox. */
@OptIn(ExperimentalLayoutApi::class)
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
    var messageIsError by remember { mutableStateOf(false) }
    var addDialog by remember { mutableStateOf(false) }
    var filterSource by remember { mutableStateOf<FeedSource?>(null) }
    var periodic by remember { mutableStateOf(repository.periodicSyncEnabled()) }

    LaunchedEffect(repository) {
        repository.load()
        loaded = true
    }
    fun runTask(block: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            message = null
            messageIsError = false
            try { block() } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Exception messages can be technical or in another language;
                // the user gets a plain next step instead.
                message = "Não foi possível concluir agora. Confira a conexão e tente novamente."
                messageIsError = true
            }
            finally { busy = false }
        }
    }

    BackHandler(enabled = busy) { /* Keep the current screen while a repository update is finishing. */ }
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Feeds RSS / Atom", "Fontes escolhidas por você e itens para revisar", onBack = if (busy) null else onBack) {
            IconButton(enabled = sources.isNotEmpty() && !busy, onClick = { runTask { repository.syncAll(); message = "Feeds consultados." } }) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Atualizar feeds")
            }
            IconButton(enabled = !busy, onClick = { addDialog = true }) { Icon(Icons.Outlined.Add, contentDescription = "Adicionar feed") }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!loaded || busy) item(key = "progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            item(key = "intro") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Adicione apenas fontes escolhidas por você. Itens novos aparecem para revisão; nenhum arquivo é baixado automaticamente.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (message != null) Text(
                        message!!,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = if (messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    VexSectionLabel("Automação")
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Atualização periódica", style = MaterialTheme.typography.titleMedium)
                            Text("Verifica fontes a cada 6 horas quando há rede. Não inicia downloads.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        VexToggle(checked = periodic, enabled = !busy, onCheckedChange = { enabled ->
                            periodic = enabled
                            runTask { repository.setPeriodicSync(enabled) }
                        })
                    }
                }
            }
            item(key = "sources-heading") { VexSectionLabel("Fontes (${sources.size})") }
            if (sources.isEmpty()) item(key = "sources-empty") {
                VexEmptyState("Nenhuma fonte adicionada", "Escolha um endereço RSS ou Atom para revisar publicações.",
                    action = { TextButton(onClick = { addDialog = true }, enabled = !busy) { Text("Adicionar fonte") } })
            }
            items(sources, key = { "source:${it.id}" }) { source ->
                VexTonalPanel(verticalSpacing = 8.dp) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(source.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(source.url, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        VexToggle(enabled = !busy, checked = source.enabled, onCheckedChange = { enabled -> runTask { repository.setSourceEnabled(source.id, enabled) } })
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled = !busy, onClick = { runTask { val found = repository.sync(source.id); message = "$found item(ns) novo(s) para revisar." } }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Atualizar")
                        }
                        TextButton(enabled = !busy, onClick = { filterSource = source }) {
                            Icon(Icons.Outlined.FilterList, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Filtros")
                        }
                        TextButton(enabled = !busy, onClick = { runTask { repository.removeSource(source.id) } }) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = null); Text("Remover")
                        }
                    }
                }
            }

            item(key = "inbox-heading") { VexSectionLabel("Caixa de revisão", "${inbox.count { !it.reviewed }} itens aguardam revisão") }
            if (inbox.isEmpty()) item(key = "inbox-empty") {
                VexEmptyState("Nenhum item para revisar", "Atualize uma fonte para consultar as publicações.")
            }
            items(inbox, key = { "entry:${it.id}" }) { entry ->
                VexTonalPanel(verticalSpacing = 6.dp) {
                    Text(entry.title, style = MaterialTheme.typography.titleSmall)
                    Text(entry.sourceTitle + (entry.publishedAt?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (entry.summary.isNotBlank()) Text(entry.summary, style = MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    val enclosure = entry.enclosureUrl
                    if (enclosure != null) {
                        TextButton(enabled = !busy, onClick = { onQueueDownload(entry.title, enclosure, entry.enclosureMime) }) {
                            Icon(Icons.Outlined.Download, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Revisar e enviar ao gerenciador")
                        }
                    } else Text("Sem anexo de download reconhecido.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(enabled = !busy, onClick = { runTask { repository.markReviewed(entry.id, !entry.reviewed) } }) {
                        Text(if (entry.reviewed) "Marcar como não revisado" else "Marcar como revisado")
                    }
                }
            }
            if (inbox.isNotEmpty()) item(key = "clear-inbox") {
                TextButton(enabled = !busy, onClick = { runTask { repository.clearInbox() } }) { Text("Limpar caixa de revisão") }
            }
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
}

@Composable
private fun AddFeedDialog(onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var urlError by remember { mutableStateOf(false) }
    VexAlertDialog(onDismissRequest = onDismiss, title = { Text("Adicionar fonte RSS / Atom") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(title, { title = it.take(100) }, label = { Text("Nome (opcional)") }, singleLine = true)
            OutlinedTextField(
                url,
                { url = it.take(2_048); urlError = false },
                label = { Text("Endereço HTTP(S) do feed") },
                isError = urlError,
                supportingText = {
                    Text(
                        if (urlError) "Informe um endereço válido começando com http:// ou https://."
                        else "Exemplo: https://exemplo.com/feed.xml"
                    )
                },
                singleLine = true,
            )
        } },
        confirmButton = { TextButton(enabled = url.isNotBlank(), onClick = {
            val candidate = url.trim()
            val valid = (candidate.startsWith("http://", ignoreCase = true) || candidate.startsWith("https://", ignoreCase = true)) &&
                candidate.substringAfter("://").isNotBlank() && candidate.none { it.isWhitespace() }
            if (valid) onAdd(title, candidate) else urlError = true
        }) { Text("Adicionar e consultar") } },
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
    VexAlertDialog(onDismissRequest = onDismiss, title = { Text("Filtros de ${source.title}") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Filtros atuam no título e resumo; exclusões têm prioridade. Separe termos por linha.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(includes, { includes = it.take(1_600) }, label = { Text("Incluir termos (opcional)") }, minLines = 2)
            OutlinedTextField(excludes, { excludes = it.take(1_600) }, label = { Text("Excluir termos") }, minLines = 2)
        } },
        confirmButton = { TextButton(onClick = { onSave(FeedRules(includes.lines(), excludes.lines())) }) { Text("Salvar filtros") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
}
