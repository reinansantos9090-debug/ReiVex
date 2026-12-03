@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.reivex.browser.projects

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun ProjectsScreen(onBack: () -> Unit) = ProjectsScreen(onBack, null, null)

@Composable
fun ProjectsScreen(
    onBack: () -> Unit,
    initialProjectId: String?,
    initialEntryId: String? = null,
    onGitHub: ((String, String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val store = remember(context.applicationContext) { ProjectsStore.get(context) }
    val projects by store.loadedProjects.collectAsState()
    val loadFailed by store.loadFailed.collectAsState()
    val savedFilters by store.filters.collectAsState()
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var selected by rememberSaveable(initialProjectId) { mutableStateOf(initialProjectId) }
    var focusedEntry by rememberSaveable(initialEntryId) { mutableStateOf(initialEntryId) }
    var query by rememberSaveable { mutableStateOf("") }
    var view by rememberSaveable { mutableStateOf("Ativos") }
    var category by rememberSaveable { mutableStateOf("") }
    var tag by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(ProjectSort.RECENT.name) }
    var filterEditor by remember { mutableStateOf(false) }
    var rankingOpen by rememberSaveable { mutableStateOf(false) }
    var rankingDays by rememberSaveable { mutableIntStateOf(ProjectActivityPeriod.WEEK.days) }
    var rankingRefresh by remember { mutableIntStateOf(0) }
    var entryQuery by rememberSaveable(selected) { mutableStateOf("") }
    var entryView by rememberSaveable(selected) { mutableStateOf("Todos") }
    var editProject by remember { mutableStateOf<Project?>(null) }
    var editEntry by remember { mutableStateOf<ProjectEntry?>(null) }
    var confirmation by remember { mutableStateOf<Pair<String, suspend () -> Unit>?>(null) }
    var running by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun perform(action: suspend () -> Unit, done: () -> Unit = {}) {
        if (running) return
        running = true
        scope.launch {
            try {
                action()
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "Não foi possível concluir a operação no armazenamento local."
            } finally { running = false }
        }
    }
    fun open(url: String) {
        if (url.isNotBlank() && validProjectUrl(url)) runCatching { links.openUri(url.trim()) }
            .onFailure { message = "Não foi possível abrir o link." }
    }
    fun back() { if (selected != null) selected = null else onBack() }
    BackHandler(selected != null) { selected = null }

    val current = projects?.firstOrNull { it.id == selected }
    LaunchedEffect(projects, selected) {
        if (selected != null && projects != null && current == null) {
            selected = null
            focusedEntry = null
            message = "Este projeto não está disponível."
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = ::back) { Text("Voltar") }
            if (current == null) TextButton(onClick = { editProject = Project() }) { Text("Novo projeto") }
            else TextButton(onClick = { editProject = current }) { Text("Editar projeto") }
        }
        Text(current?.name ?: "Projetos", style = MaterialTheme.typography.headlineSmall)
        if (loadFailed) {
            Text("Não foi possível carregar os projetos.")
            TextButton(onClick = { scope.launch { store.refresh() } }) { Text("Tentar novamente") }
        } else if (projects == null) {
            CircularProgressIndicator(Modifier.padding(16.dp))
        } else if (current == null) {
            val allProjects = projects.orEmpty()
            val filtered = remember(allProjects, view, category, tag, query, order) {
                allProjects.asSequence()
                    .filter { when (view) {
                        "Ativos" -> !it.archived
                        "Arquivados" -> it.archived
                        "Favoritos" -> it.favorite
                        else -> true
                    } }
                    .filter { category.isEmpty() || it.category == category }
                    .filter { tag.isEmpty() || tag in it.tags }
                    .filter { p -> (listOf(p.name, p.description, p.category, p.language, p.technology, p.repository, p.status) + p.tags)
                        .any { it.contains(query.trim(), ignoreCase = true) } }
                    .let { list -> when (ProjectSort.valueOf(order)) {
                        ProjectSort.NAME -> list.sortedBy { it.name.lowercase() }
                        ProjectSort.PRIORITY -> list.sortedByDescending { it.priority.ordinal }
                        ProjectSort.CUSTOM -> list.sortedWith(compareBy<Project> { it.sortOrder }.thenBy { it.name.lowercase() })
                        ProjectSort.RECENT -> list
                    } }
                    .toList()
            }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Pesquisar projetos") }, singleLine = true)
            FlowRow {
                Choice(view, projectViews) { view = it }
                val categories = allProjects.map { it.category }.filter(String::isNotBlank).distinct().sorted()
                Pick(if (category.isEmpty()) "Todas as categorias" else category,
                    listOf("" to "Todas as categorias") + categories.map { it to it }) { category = it }
                val tags = allProjects.flatMap(Project::tags).distinct().sorted()
                Pick(if (tag.isEmpty()) "Todas as tags" else tag,
                    listOf("" to "Todas as tags") + tags.map { it to it }) { tag = it }
                Choice(ProjectSort.valueOf(order).label, ProjectSort.entries.map { it.label }) { selectedOrder ->
                    order = ProjectSort.entries.first { it.label == selectedOrder }.name
                }
            }
            FlowRow {
                if (savedFilters.isNotEmpty()) {
                    Pick("Filtros salvos", savedFilters.map { it.id to it.name }) { id ->
                        val filter = savedFilters.firstOrNull { it.id == id } ?: return@Pick
                        query = filter.query; view = filter.view; category = filter.category
                        tag = filter.tag; order = filter.order.name
                    }
                    Pick("Excluir filtro", savedFilters.map { it.id to it.name }) { id ->
                        confirmation = "Excluir este filtro salvo?" to { store.deleteFilter(id) }
                    }
                }
                TextButton(onClick = { filterEditor = true }) { Text("Salvar filtro") }
                if (allProjects.any { !it.archived }) TextButton(onClick = { rankingOpen = !rankingOpen }) {
                    Text(if (rankingOpen) "Ocultar atividade" else "Projetos mais ativos")
                }
            }
            val ranking = if (rankingOpen && allProjects.any { !it.archived }) {
                val period = ProjectActivityPeriod.entries.first { it.days == rankingDays }
                val results = remember(store, period, rankingRefresh) {
                    store.activityRanking(period).map<List<ProjectActivityRank>, ProjectActivityRankingState> {
                        ProjectActivityRankingState.Ready(it)
                    }.catch { emit(ProjectActivityRankingState.Failed) }
                }
                key(period, rankingRefresh) {
                    val state by results.collectAsState(initial = ProjectActivityRankingState.Loading)
                    state
                }
            } else null
            if (filtered.isEmpty()) Text(if (allProjects.isEmpty()) "Nenhum projeto cadastrado." else "Nenhum projeto corresponde aos filtros.")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (ranking != null) item(key = "activity-ranking") {
                    ProjectActivityRanking(ranking, rankingDays, onPeriod = { rankingDays = it },
                        onReload = { rankingRefresh++ }, onOpen = { selected = it; focusedEntry = null })
                }
                items(filtered, key = Project::id) { p ->
                    Card(Modifier.fillMaxWidth().clickable { selected = p.id; focusedEntry = null }) {
                        Column(Modifier.padding(12.dp)) {
                            Text(listOf(p.icon, p.name).filter(String::isNotBlank).joinToString(" "), style = MaterialTheme.typography.titleMedium)
                            val info = listOf(p.category, p.version, p.status).filter(String::isNotBlank).joinToString(" · ")
                            if (info.isNotEmpty()) Text(info)
                            if (p.description.isNotBlank()) Text(p.description, maxLines = 2)
                            Text("Prioridade: ${p.priority.label}")
                            if (p.tags.isNotEmpty()) Text(p.tags.joinToString(" · "), maxLines = 1)
                        }
                    }
                }
            }
        } else {
            val entryFlow = remember(current.id, store) {
                store.entries(current.id).map<List<ProjectEntry>, Result<List<ProjectEntry>>>({ Result.success(it) })
                    .catch { emit(Result.failure(it)) }
            }
            val entryResult by entryFlow.collectAsState(initial = null)
            val entries = entryResult?.getOrNull()
            val storedEntries = entries.orEmpty()
            val tasks = storedEntries.filter { it.kind == EntryKind.TASK }
            val filtered = storedEntries.filter {
                val focus = focusedEntry
                if (focus != null) it.id == focus else
                    (entryView == "Todos" || it.kind.label == entryView || (it.kind == EntryKind.TASK && it.status.label == entryView)) &&
                        listOf(it.title, it.body, it.url).any { value -> value.contains(entryQuery.trim(), ignoreCase = true) }
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    if (current.description.isNotBlank()) Text(current.description)
                    listOf("Categoria" to current.category, "Linguagem" to current.language, "Tecnologia" to current.technology,
                        "Versão" to current.version, "Status" to current.status).forEach { (label, value) ->
                        if (value.isNotBlank()) Text("$label: $value")
                    }
                    Text("Criado em " + DateFormat.getDateInstance().format(Date(current.created)))
                    FlowRow {
                        if (current.website.isNotBlank()) TextButton(onClick = { open(current.website) }) { Text("Site oficial") }
                        if (current.repository.isNotBlank()) TextButton(onClick = { open(current.repository) }) { Text("Repositório") }
                        val github = com.reivex.browser.github.GithubRepo.projectLink(current.repository)
                        if (github != null && onGitHub != null) TextButton(onClick = { onGitHub(current.id, github.fullName) }) {
                            Text("Consultar no GitHub")
                        }
                        TextButton(onClick = { perform({ store.save(current.copy(favorite = !current.favorite)) }) }) {
                            Text(if (current.favorite) "Remover favorito" else "Favoritar")
                        }
                        TextButton(onClick = {
                            confirmation = (if (current.archived) "Restaurar projeto?" else "Arquivar projeto?") to
                                { store.save(current.copy(archived = !current.archived)) }
                        }) { Text(if (current.archived) "Restaurar" else "Arquivar") }
                        TextButton(onClick = {
                            confirmation = "Excluir projeto e todos os seus itens? Esta ação não pode ser desfeita." to
                                { store.deleteProject(current.id); selected = null }
                        }) { Text("Excluir", color = MaterialTheme.colorScheme.error) }
                    }
                    if (current.tags.isNotEmpty()) Text(current.tags.joinToString(" · "))
                    if (entries != null) TaskAnalytics(tasks)
                    if (focusedEntry != null) TextButton(onClick = { focusedEntry = null }) { Text("Mostrar todos os itens") }
                    FlowRow {
                        EntryKind.entries.forEach { kind ->
                            TextButton(onClick = { editEntry = ProjectEntry(projectId = current.id, kind = kind) }) { Text("+ ${kind.label}") }
                        }
                    }
                    OutlinedTextField(entryQuery, { entryQuery = it }, Modifier.fillMaxWidth(), label = { Text("Pesquisar neste projeto") }, singleLine = true)
                    Choice(entryView, listOf("Todos") + EntryKind.entries.map { it.label } + TaskStatus.entries.map { it.label }) { entryView = it }
                    if (entryResult?.isFailure == true) Text("Não foi possível carregar os itens. Saia do projeto e tente novamente.")
                    else if (entries == null) CircularProgressIndicator(Modifier.padding(8.dp))
                    if (entries != null && filtered.isEmpty()) Text("Nenhum item encontrado.")
                }
                com.reivex.browser.github.GithubRepo.projectLink(current.repository)?.let { repository ->
                    item(key = "public-github:${repository.fullName}") { ProjectGithubPreview(repository) }
                }
                items(filtered, key = ProjectEntry::id) { entry ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(entry.title, style = MaterialTheme.typography.titleMedium)
                            Text(DateFormat.getDateInstance().format(Date(entry.created)))
                            Text(if (entry.kind == EntryKind.TASK)
                                listOf(entry.kind.label, entry.status.label, entry.priority.label, entry.deadline).filter(String::isNotBlank).joinToString(" · ")
                                else entry.kind.label)
                            if (entry.body.isNotBlank()) Text(entry.body)
                            FlowRow {
                                if (entry.url.isNotBlank()) TextButton(onClick = { open(entry.url) }) { Text("Abrir referência") }
                                if (entry.kind == EntryKind.TASK && entry.status != TaskStatus.DONE) {
                                    TextButton(onClick = { perform({ store.save(entry.copy(status = TaskStatus.DONE)) }) }) { Text("Concluir") }
                                }
                                TextButton(onClick = { editEntry = entry }) { Text("Editar") }
                                TextButton(onClick = { confirmation = "Excluir este item?" to { store.deleteEntry(entry.id) } }) { Text("Excluir") }
                            }
                        }
                    }
                }
            }
        }
    }

    editProject?.let { initial ->
        var value by remember(initial.id) { mutableStateOf(initial) }
        var tagsText by remember(initial.id) { mutableStateOf(initial.tags.joinToString(", ")) }
        var orderText by remember(initial.id) { mutableStateOf(initial.sortOrder.toString()) }
        val tags = tagsText.split(',').map(String::trim).filter(String::isNotBlank).distinctBy { it.lowercase() }
        val validTags = tags.size <= 32 && tags.none { it.length > 50 }
        val position = orderText.toIntOrNull()?.takeIf { it in 0..999999 }
        EditDialog(if (projects.orEmpty().any { it.id == initial.id }) "Editar projeto" else "Novo projeto",
            value.name.isNotBlank() && validProjectUrl(value.website) && validProjectUrl(value.repository) && validTags && position != null,
            running, { editProject = null }, {
                perform({ store.save(value.copy(tags = tags, sortOrder = checkNotNull(position))) }, { selected = value.id; editProject = null })
            }) {
            Field("Nome", value.name) { value = value.copy(name = it) }
            Field("Descrição", value.description, true) { value = value.copy(description = it) }
            Field("Ícone (texto ou emoji)", value.icon) { value = value.copy(icon = it.take(16)) }
            Field("Categoria", value.category) { value = value.copy(category = it) }
            Field("Tags separadas por vírgula", tagsText, error = !validTags) { tagsText = it }
            Field("Ordem personalizada (0–999999)", orderText, error = position == null) { orderText = it }
            Text("Prioridade")
            Choice(value.priority.label, Priority.entries.map { it.label }) { label ->
                value = value.copy(priority = Priority.entries.first { it.label == label })
            }
            Field("Linguagem", value.language) { value = value.copy(language = it) }
            Field("Tecnologia", value.technology) { value = value.copy(technology = it) }
            Field("URL do repositório", value.repository, error = !validProjectUrl(value.repository)) { value = value.copy(repository = it) }
            Field("Site oficial", value.website, error = !validProjectUrl(value.website)) { value = value.copy(website = it) }
            Field("Versão atual", value.version) { value = value.copy(version = it) }
            Field("Status", value.status) { value = value.copy(status = it) }
        }
    }

    editEntry?.let { initial ->
        var value by remember(initial.id) { mutableStateOf(initial) }
        EditDialog(initial.kind.label, value.title.isNotBlank() && validProjectUrl(value.url) &&
            (value.kind != EntryKind.LINK || value.url.isNotBlank()) && validDeadline(value.deadline),
            running, { editEntry = null }, { perform({ store.save(value) }, { editEntry = null }) }) {
            Field("Título", value.title) { value = value.copy(title = it) }
            Field("Descrição", value.body, true) { value = value.copy(body = it) }
            Field("URL da referência", value.url, error = !validProjectUrl(value.url)) { value = value.copy(url = it) }
            if (value.kind == EntryKind.TASK) {
                Text("Prioridade")
                Choice(value.priority.label, Priority.entries.map { it.label }) { label -> value = value.copy(priority = Priority.entries.first { it.label == label }) }
                Text("Status")
                Choice(value.status.label, TaskStatus.entries.map { it.label }) { label -> value = value.copy(status = TaskStatus.entries.first { it.label == label }) }
                Field("Prazo (AAAA-MM-DD)", value.deadline, error = !validDeadline(value.deadline)) { value = value.copy(deadline = it) }
            }
        }
    }

    if (filterEditor) {
        var name by remember { mutableStateOf("") }
        EditDialog("Salvar filtro atual", name.isNotBlank() && name.length <= 80, running, { filterEditor = false }, {
            perform({ store.save(SavedProjectFilter(name = name, query = query, view = view,
                category = category, tag = tag, order = ProjectSort.valueOf(order))) }, { filterEditor = false })
        }) {
            Field("Nome do filtro", name) { name = it }
        }
    }
    confirmation?.let { (question, action) ->
        AlertDialog(onDismissRequest = { if (!running) confirmation = null }, title = { Text(question) },
            confirmButton = { TextButton(enabled = !running, onClick = { perform(action) { confirmation = null } }) { Text("Confirmar") } },
            dismissButton = { TextButton(enabled = !running, onClick = { confirmation = null }) { Text("Cancelar") } })
    }
    message?.let { text ->
        AlertDialog(onDismissRequest = { message = null }, text = { Text(text) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("Fechar") } })
    }
}

@Composable
private fun Choice(selected: String, options: List<String>, change: (String) -> Unit) =
    Pick(selected, options.map { it to it }, change)

@Composable
private fun Pick(selected: String, options: List<Pair<String, String>>, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text("$selected ▾") }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEach { (id, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { change(id); expanded = false })
            }
        }
    }
}

@Composable
private fun TaskAnalytics(tasks: List<ProjectEntry>) {
    var period by rememberSaveable { mutableStateOf("Todo período") }
    val visible = remember(tasks, period) {
        val start = when (period) {
            "Últimos 7 dias" -> System.currentTimeMillis() - 7 * 86_400_000L
            "Últimos 30 dias" -> System.currentTimeMillis() - 30 * 86_400_000L
            else -> null
        }
        if (start == null) tasks else tasks.filter { it.created >= start || (it.completedAt ?: Long.MIN_VALUE) >= start }
    }
    Text("Atividade das tarefas", style = MaterialTheme.typography.titleMedium)
    Choice(period, listOf("Todo período", "Últimos 7 dias", "Últimos 30 dias")) { period = it }
    if (visible.isEmpty()) {
        Text("Nenhuma tarefa criada ou concluída no período.")
        return
    }
    Text("Status atuais de tarefas criadas ou concluídas no período")
    val counts = visible.groupingBy(ProjectEntry::status).eachCount()
    TaskStatus.entries.forEach { status ->
        val count = counts[status] ?: 0
        Text("${status.label}: $count de ${visible.size}")
        LinearProgressIndicator(progress = { count.toFloat() / visible.size }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Field(label: String, value: String, multiline: Boolean = false, error: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) },
        singleLine = !multiline, maxLines = if (multiline) 5 else 1, isError = error)
}

@Composable
private fun EditDialog(title: String, valid: Boolean, busy: Boolean, dismiss: () -> Unit, save: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(onDismissRequest = { if (!busy) dismiss() }, title = { Text(title) },
        text = { Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() } },
        confirmButton = { TextButton(enabled = valid && !busy, onClick = save) { Text("Salvar") } },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text("Cancelar") } })
}
