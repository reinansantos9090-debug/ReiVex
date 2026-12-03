package com.reivex.browser.activity

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.activity.monitoring.MonitorDialog
import com.reivex.browser.activity.monitoring.PublicActivityMonitor
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActivityScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repository = remember(context) { ActivityRepository.get(context) }
    val scope = rememberCoroutineScope()
    val events by remember(repository) { repository.observe() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf<ActivityKind?>(null) }
    var onlyUnread by rememberSaveable { mutableStateOf(false) }
    var newestFirst by rememberSaveable { mutableStateOf(true) }
    var showMonitor by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var showRecording by rememberSaveable { mutableStateOf(false) }
    var pendingKinds by remember { mutableStateOf<Set<ActivityKind>?>(null) }
    var error by remember { mutableStateOf(false) }
    val enabledKinds by repository.enabledKinds.collectAsStateWithLifecycle()
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var filterOpen by remember { mutableStateOf(false) }
    val formatter = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    val selected = events.firstOrNull { it.key == selectedKey }
    val sections = remember(events, search, onlyUnread, filter, newestFirst) {
        val filtered = events.filter {
            (filter == null || it.kind == filter) && (!onlyUnread || !it.isRead) &&
                (it.title.contains(search, ignoreCase = true) || it.detail.contains(search, ignoreCase = true))
        }
        (if (newestFirst) filtered else filtered.asReversed()).groupBy { formatter.format(Date(it.occurredAt)) }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onBack) { Text("Voltar") }
            Row {
                TextButton({ pendingKinds = enabledKinds; showRecording = true; error = false }) { Text("Registro") }
                TextButton({ confirmClear = true }, enabled = events.isNotEmpty()) { Text("Limpar") }
            }
        }
        Text("Atividades", style = MaterialTheme.typography.headlineMedium)
        TextButton({ showMonitor = true }) { Text("Acompanhar GitHub") }
        OutlinedTextField(search, { search = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Buscar atividade") }, singleLine = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box {
                TextButton({ filterOpen = true }) { Text(filter?.label ?: "Todos os tipos") }
                DropdownMenu(filterOpen, { filterOpen = false }) {
                    (listOf<ActivityKind?>(null) + ActivityKind.entries).forEach { kind ->
                        DropdownMenuItem(text = { Text(kind?.label ?: "Todos os tipos") }, onClick = {
                            filter = kind
                            filterOpen = false
                        })
                    }
                }
            }
            FilterChip(onlyUnread, { onlyUnread = !onlyUnread }, label = { Text("Não lidas") })
            TextButton({ newestFirst = !newestFirst }) { Text(if (newestFirst) "Mais recentes" else "Mais antigas") }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (sections.isEmpty()) item {
                Text(if (events.isEmpty()) "Nenhuma atividade registrada." else "Nenhuma atividade corresponde aos filtros.")
            }
            sections.forEach { (date, entries) ->
                item(key = "date:$date") { Text(date, style = MaterialTheme.typography.titleMedium) }
                items(entries, key = { "event:${it.key}" }) { event ->
                    OutlinedCard(onClick = {
                        selectedKey = event.key
                        scope.launch { repository.markRead(event.key) }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(event.title, style = MaterialTheme.typography.titleMedium)
                            Text("${event.kind.label} • ${if (event.isRead) "Lida" else "Não lida"}")
                        }
                    }
                }
            }
        }
    }

    if (showMonitor) MonitorDialog(ActivityKind.GITHUB in enabledKinds) { showMonitor = false }

    if (showRecording) AlertDialog(
        onDismissRequest = { showRecording = false; pendingKinds = null },
        title = { Text("O que registrar") },
        text = {
            Column {
                Text("Estas opções afetam novos eventos. O histórico existente não será apagado.")
                ActivityKind.entries.forEach { kind ->
                    val chosen = pendingKinds ?: enabledKinds
                    Row {
                        Checkbox(kind in chosen, onCheckedChange = { enabled ->
                            pendingKinds = if (enabled) chosen + kind else chosen - kind
                        })
                        Text(kind.label, modifier = Modifier.padding(top = 12.dp))
                    }
                }
                if (error) Text("Não foi possível salvar a preferência.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton({
            val chosen = pendingKinds ?: enabledKinds
            scope.launch {
                try {
                    val githubChanged = (ActivityKind.GITHUB in chosen) !=
                        (ActivityKind.GITHUB in repository.enabledKinds.value)
                    if (githubChanged) PublicActivityMonitor.get(context).discardBaselines()
                    if (repository.setRecording(chosen)) { showRecording = false; pendingKinds = null }
                    else error = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = true
                }
            }
        }) { Text("Salvar") } },
        dismissButton = { TextButton({ showRecording = false; pendingKinds = null }) { Text("Cancelar") } },
    )
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false }, title = { Text("Limpar atividades?") },
        text = { Text("O histórico local será apagado. Seus downloads e projetos não serão alterados.") },
        confirmButton = { TextButton({ confirmClear = false; scope.launch { repository.clear() } }) { Text("Limpar histórico") } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("Cancelar") } },
    )
    if (selected != null) AlertDialog(
        onDismissRequest = { selectedKey = null }, title = { Text(selected.title) },
        text = { Text(listOf(selected.kind.label, DateFormat.getDateTimeInstance().format(Date(selected.occurredAt)),
            selected.detail).filter { it.isNotBlank() }.joinToString("\n\n")) },
        confirmButton = { TextButton({ selectedKey = null }) { Text("Fechar") } },
    )
}
