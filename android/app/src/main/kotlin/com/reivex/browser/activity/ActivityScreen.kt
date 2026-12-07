package com.reivex.browser.activity

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.activity.monitoring.PublicActivityMonitor
import com.reivex.browser.activity.monitoring.PublicActivityMonitorScreen
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private enum class ActivityPage { TIMELINE, EVENT, RECORDING, MONITOR }
private data class ActivityLoad(val events: List<ActivityEvent>, val failed: Boolean = false)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ActivityScreen(onBack: () -> Unit, downloadsOnly: Boolean = false) {
    val context = LocalContext.current
    val repository = remember(context) { ActivityRepository.get(context) }
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    val visibleKinds = if (downloadsOnly) downloadActivityKinds else ActivityKind.entries
    val load: ActivityLoad? by remember(repository, reload, downloadsOnly) {
        repository.observe(if (downloadsOnly) downloadActivityKinds else null).map { ActivityLoad(it) }.catch { emit(ActivityLoad(emptyList(), failed = true)) }
    }.collectAsStateWithLifecycle(initialValue = null)
    val events = load?.events.orEmpty()
    val enabledKinds by repository.enabledKinds.collectAsStateWithLifecycle()
    val scroll = rememberLazyListState()
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf<ActivityKind?>(null) }
    var onlyUnread by rememberSaveable { mutableStateOf(false) }
    var newestFirst by rememberSaveable { mutableStateOf(true) }
    var page by rememberSaveable { mutableStateOf(ActivityPage.TIMELINE) }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingKinds by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var filterOpen by remember { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun timeline() {
        if (busy) return
        pendingKinds = null
        selectedKey = null
        message = null
        page = ActivityPage.TIMELINE
    }
    fun execute(failure: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = failure
            } finally {
                busy = false
            }
        }
    }

    BackHandler(enabled = page != ActivityPage.TIMELINE || busy) { timeline() }
    if (!downloadsOnly && page == ActivityPage.MONITOR) {
        PublicActivityMonitorScreen(ActivityKind.GITHUB in enabledKinds, ::timeline)
        return
    }
    if (page == ActivityPage.RECORDING) {
        val chosen = pendingKinds?.toSet() ?: enabledKinds.mapTo(mutableSetOf()) { it.name }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            VexScreenHeader(title = "Registro de atividades", onBack = if (busy) null else ::timeline)
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VexSectionLabel("Eventos registrados", "A escolha vale para novos eventos e não apaga o histórico.")
                visibleKinds.forEach { kind ->
                    val isChecked = kind.name in chosen
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(isChecked, enabled = !busy, role = Role.Checkbox) { enabled ->
                            pendingKinds = ArrayList(if (enabled) chosen + kind.name else chosen - kind.name)
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(isChecked, onCheckedChange = null, enabled = !busy)
                        Spacer(Modifier.width(12.dp))
                        Text(kind.label)
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(
                    enabled = !busy,
                    onClick = { execute("Não foi possível salvar a preferência.") {
                        val kinds = ActivityKind.entries.filterTo(mutableSetOf()) { it.name in chosen }
                        val changed = (ActivityKind.GITHUB in kinds) != (ActivityKind.GITHUB in repository.enabledKinds.value)
                        if (changed) PublicActivityMonitor.get(context).discardBaselines()
                        check(repository.setRecording(kinds))
                        busy = false
                        timeline()
                    } },
                ) { Text("Salvar preferências") }
            }
        }
        return
    }
    if (page == ActivityPage.EVENT) {
        val event = events.firstOrNull { it.key == selectedKey }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            VexScreenHeader(title = "Detalhe da atividade", onBack = ::timeline)
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    event != null -> {
                        VexSectionLabel(event.title, event.kind.label)
                        Text(DateFormat.getDateTimeInstance().format(Date(event.occurredAt)),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (event.detail.isNotBlank()) Text(event.detail)
                    }
                    load == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    else -> VexEmptyState("Atividade indisponível", "O item não está mais no histórico local.")
                }
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
        return
    }

    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.FULL) }
    val timeFormat = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val dated = remember(events, dateFormat) { events.map { dateFormat.format(Date(it.occurredAt)) to it } }
    val sections = remember(dated, search, filter, onlyUnread, newestFirst) {
        val query = search.trim()
        val filtered = dated.filter { (_, event) ->
            (filter == null || filter == event.kind) && (!onlyUnread || !event.isRead) &&
                (event.title.contains(query, ignoreCase = true) || event.detail.contains(query, ignoreCase = true))
        }
        (if (newestFirst) filtered else filtered.asReversed()).groupBy({ it.first }, { it.second })
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        VexScreenHeader(title = "Atividades", onBack = if (busy) null else onBack) {
            Box {
                IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "Opções de atividades")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Preferências de registro") }, leadingIcon = { Icon(Icons.Rounded.Tune, contentDescription = null) }, onClick = {
                        menuOpen = false
                        pendingKinds = ArrayList(enabledKinds.map { it.name })
                        message = null
                        page = ActivityPage.RECORDING
                    })
                    if (!downloadsOnly) DropdownMenuItem(text = { Text("Acompanhar GitHub público") }, leadingIcon = { Icon(Icons.Rounded.Language, contentDescription = null) }, onClick = {
                        menuOpen = false
                        page = ActivityPage.MONITOR
                    })
                    DropdownMenuItem(text = { Text("Limpar histórico") }, leadingIcon = { Icon(Icons.Rounded.DeleteSweep, contentDescription = null) }, enabled = events.isNotEmpty(), onClick = {
                        menuOpen = false
                        confirmClear = true
                    })
                }
            }
        }
        LazyColumn(
            Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth(), state = scroll,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        ) {
            item(key = "controls") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(search, { search = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Buscar atividade") }, leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box {
                            FilterChip(filter != null, { filterOpen = true }, label = { Text(filter?.label ?: "Todos os tipos") })
                            DropdownMenu(filterOpen, { filterOpen = false }) {
                                (listOf<ActivityKind?>(null) + visibleKinds).forEach { kind ->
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
                    if (busy || load == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            if (load?.failed == true) item(key = "failure") {
                VexEmptyState("Histórico indisponível", "Não foi possível ler as atividades locais.",
                    modifier = Modifier.padding(top = 16.dp),
                    action = { TextButton(onClick = { reload++ }) { Text("Tentar novamente") } })
            } else if (load != null && sections.isEmpty()) item(key = "empty") {
                VexEmptyState(
                    if (events.isEmpty()) "Nenhuma atividade ainda" else "Sem resultados",
                    if (events.isEmpty()) {
                        if (downloadsOnly) "Eventos de downloads e do navegador aparecem aqui."
                        else "Eventos dos módulos aparecem aqui conforme as suas preferências de registro."
                    }
                    else "Tente outro termo ou ajuste os filtros.",
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            sections.forEach { (date, entries) ->
                item(key = "day:$date") { VexSectionLabel(date, modifier = Modifier.padding(top = 20.dp, bottom = 6.dp)) }
                items(entries, key = { "event:${it.key}" }) { event ->
                    ListItem(
                        headlineContent = { Text(event.title) },
                        supportingContent = { Text("${event.kind.label} · ${timeFormat.format(Date(event.occurredAt))}") },
                        trailingContent = if (!event.isRead) {
                            { Text("Nova", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium) }
                        } else null,
                        modifier = Modifier.clickable(enabled = !busy, role = Role.Button) {
                            selectedKey = event.key
                            message = null
                            page = ActivityPage.EVENT
                            if (!event.isRead) execute("Não foi possível marcar como lida.") { repository.markRead(event.key) }
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    )
                }
            }
        }
    }
    if (confirmClear) VexAlertDialog(
        onDismissRequest = { confirmClear = false }, title = { Text("Limpar atividades?") },
        text = { Text(if (downloadsOnly) "Serão apagados apenas os eventos de downloads e do navegador. Nenhum arquivo será apagado."
            else "O histórico local será apagado. Seus downloads e projetos não serão alterados.") },
        confirmButton = { TextButton({
            confirmClear = false
            execute("Não foi possível limpar o histórico.") { repository.clear(if (downloadsOnly) downloadActivityKinds else null) }
        }) { Text("Limpar histórico") } },
        dismissButton = { TextButton({ confirmClear = false }) { Text("Cancelar") } },
    )
}
