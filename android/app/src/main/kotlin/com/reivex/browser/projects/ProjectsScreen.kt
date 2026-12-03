package com.reivex.browser.projects

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.github.GithubRepo
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private enum class ProjectPage { OVERVIEW, ENTRIES, TASK_ACTIVITY, REPOSITORY }
private enum class ProjectListPage { LIST, FILTERS, RANKING }
private sealed interface ProjectEditor {
    data class Overview(val initial: Project) : ProjectEditor
    data class Entry(val initial: ProjectEntry) : ProjectEditor
    data object Filter : ProjectEditor
}

private val EntryKind.sectionName: String
    get() = when (this) {
        EntryKind.TASK -> "Tarefas"
        EntryKind.NOTE -> "Anotações"
        EntryKind.DOC -> "Documentação"
        EntryKind.LINK -> "Links"
    }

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
    val projects by store.loadedProjects.collectAsStateWithLifecycle()
    val loadFailed by store.loadFailed.collectAsStateWithLifecycle()
    val savedFilters by store.filters.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var selected by rememberSaveable(initialProjectId) { mutableStateOf(initialProjectId) }
    var focusedEntry by rememberSaveable(initialEntryId) { mutableStateOf(initialEntryId) }
    var query by rememberSaveable { mutableStateOf("") }
    var view by rememberSaveable { mutableStateOf("Ativos") }
    var category by rememberSaveable { mutableStateOf("") }
    var tag by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(ProjectSort.RECENT) }
    var listPage by rememberSaveable { mutableStateOf(ProjectListPage.LIST) }
    var page by rememberSaveable(initialProjectId, initialEntryId) {
        mutableStateOf(if (initialEntryId != null) ProjectPage.ENTRIES else ProjectPage.OVERVIEW)
    }
    var rankingDays by rememberSaveable { mutableIntStateOf(ProjectActivityPeriod.WEEK.days) }
    var rankingRefresh by remember { mutableIntStateOf(0) }
    var entryQuery by rememberSaveable { mutableStateOf("") }
    var entryKind by rememberSaveable { mutableStateOf<EntryKind?>(null) }
    var taskStatus by rememberSaveable { mutableStateOf<TaskStatus?>(null) }
    var editor by remember { mutableStateOf<ProjectEditor?>(null) }
    var confirmation by remember { mutableStateOf<Pair<String, suspend () -> Unit>?>(null) }
    var confirmationError by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    fun feedback(message: String) { scope.launch { snackbar.showSnackbar(message) } }
    fun perform(action: suspend () -> Unit, done: () -> Unit = {}, failed: (String) -> Unit = ::feedback) {
        if (running) return
        running = true
        scope.launch {
            try {
                action()
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed("Não foi possível concluir a operação no armazenamento local.")
            } finally { running = false }
        }
    }
    fun open(url: String) {
        if (url.isNotBlank() && validProjectUrl(url)) runCatching { links.openUri(url.trim()) }
            .onFailure { feedback("Não foi possível abrir o link.") }
    }
    fun pickProject(id: String) {
        selected = id
        focusedEntry = null
        entryQuery = ""
        entryKind = null
        taskStatus = null
        page = ProjectPage.OVERVIEW
    }
    fun pickEntries(kind: EntryKind?) {
        focusedEntry = null
        entryQuery = ""
        entryKind = kind
        taskStatus = null
        page = ProjectPage.ENTRIES
    }
    fun back() {
        if (running) return
        when {
            editor != null -> editor = null
            selected != null && page != ProjectPage.OVERVIEW -> {
                page = ProjectPage.OVERVIEW
                focusedEntry = null
            }
            selected != null -> {
                selected = null
                focusedEntry = null
            }
            listPage != ProjectListPage.LIST -> listPage = ProjectListPage.LIST
            else -> onBack()
        }
    }
    BackHandler(running || editor != null || selected != null || listPage != ProjectListPage.LIST, ::back)

    val current = projects?.firstOrNull { it.id == selected }
    LaunchedEffect(projects, selected) {
        if (selected != null && projects != null && current == null) {
            selected = null
            focusedEntry = null
            page = ProjectPage.OVERVIEW
            feedback("Este projeto não está disponível.")
        }
    }

    Scaffold(modifier = Modifier.fillMaxSize().imePadding(), snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background, contentWindowInsets = WindowInsets(0, 0, 0, 0)) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            when (val activeEditor = editor) {
                is ProjectEditor.Overview -> ProjectForm(
                    initial = activeEditor.initial,
                    existing = projects.orEmpty().any { it.id == activeEditor.initial.id },
                    busy = running, back = ::back,
                    save = { value -> perform({ store.save(value) }, {
                        if (selected != value.id) pickProject(value.id)
                        editor = null
                    }) },
                )
                is ProjectEditor.Entry -> EntryForm(activeEditor.initial, running, ::back) { value ->
                    perform({ store.save(value) }, { editor = null })
                }
                ProjectEditor.Filter -> {
                    var name by remember { mutableStateOf("") }
                    ProjectFormPage("Salvar filtro atual", "Dê um nome a esta combinação de filtros.",
                        name.isNotBlank() && name.length <= 80, running, ::back, {
                            perform({ store.save(SavedProjectFilter(name = name, query = query, view = view,
                                category = category, tag = tag, order = order)) }, { editor = null })
                        }) {
                        Field("Nome do filtro", name) { name = it.take(80) }
                    }
                }
                null -> when {
                    loadFailed -> {
                        VexScreenHeader("Projetos", onBack = ::back)
                        VexEmptyState("Projetos indisponíveis", "Não foi possível carregar os dados locais.",
                            modifier = Modifier.padding(16.dp), action = {
                                TextButton(onClick = { scope.launch { store.refresh() } }) { Text("Tentar novamente") }
                            })
                    }
                    projects == null -> {
                        VexScreenHeader("Projetos", onBack = ::back)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    current == null && listPage == ProjectListPage.FILTERS -> {
                        val all = projects.orEmpty()
                        val categories = remember(all) { all.map { it.category }.filter(String::isNotBlank).distinct().sorted() }
                        val tags = remember(all) { all.flatMap(Project::tags).distinct().sorted() }
                        VexScreenHeader("Filtros de projetos", "Personalize a lista de projetos", ::back)
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            VexSectionLabel("Exibição")
                            Choice(view, projectViews) { view = it }
                            VexSectionLabel("Categoria e tags")
                            Pick(category.ifBlank { "Todas as categorias" },
                                listOf("" to "Todas as categorias") + categories.map { it to it }) { category = it }
                            Pick(tag.ifBlank { "Todas as tags" },
                                listOf("" to "Todas as tags") + tags.map { it to it }) { tag = it }
                            VexSectionLabel("Ordenação")
                            Choice(order.label, ProjectSort.entries.map { it.label }) { label ->
                                order = ProjectSort.entries.first { it.label == label }
                            }
                            HorizontalDivider()
                            VexSectionLabel("Filtros salvos")
                            if (savedFilters.isNotEmpty()) {
                                Pick("Carregar filtro", savedFilters.map { it.id to it.name }) { id ->
                                    val filter = savedFilters.firstOrNull { it.id == id } ?: return@Pick
                                    query = filter.query
                                    view = filter.view
                                    category = filter.category
                                    tag = filter.tag
                                    order = filter.order
                                }
                                Pick("Excluir filtro", savedFilters.map { it.id to it.name }) { id ->
                                    confirmation = "Excluir este filtro salvo?" to { store.deleteFilter(id) }
                                }
                            }
                            OutlinedButton(onClick = { editor = ProjectEditor.Filter }) { Text("Salvar filtro atual") }
                            Button(onClick = ::back) { Text("Ver projetos") }
                        }
                    }
                    current == null && listPage == ProjectListPage.RANKING -> {
                        VexScreenHeader("Atividade dos projetos", "Histórico de tarefas", ::back)
                        val period = ProjectActivityPeriod.entries.first { it.days == rankingDays }
                        val results = remember(store, period, rankingRefresh) {
                            store.activityRanking(period).map<List<ProjectActivityRank>, ProjectActivityRankingState> {
                                ProjectActivityRankingState.Ready(it)
                            }.catch { emit(ProjectActivityRankingState.Failed) }
                        }
                        val state by key(period, rankingRefresh) {
                            results.collectAsStateWithLifecycle(initialValue = ProjectActivityRankingState.Loading)
                        }
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                            ProjectActivityRanking(state, rankingDays, onPeriod = { rankingDays = it },
                                onReload = { rankingRefresh++ }, onOpen = ::pickProject)
                        }
                    }
                    current == null -> {
                        VexScreenHeader("Projetos", "Organize seu trabalho, mesmo offline", ::back) {
                            IconButton(onClick = { editor = ProjectEditor.Overview(Project()) }) {
                                Icon(Icons.Default.Add, "Novo projeto")
                            }
                        }
                        val all = projects.orEmpty()
                        val filtered = remember(all, view, category, tag, query, order) {
                            all.asSequence()
                                .filter { when (view) {
                                    "Ativos" -> !it.archived
                                    "Arquivados" -> it.archived
                                    "Favoritos" -> it.favorite
                                    else -> true
                                } }
                                .filter { category.isEmpty() || it.category == category }
                                .filter { tag.isEmpty() || tag in it.tags }
                                .filter { p -> (listOf(p.name, p.description, p.category, p.language, p.technology,
                                    p.repository, p.status) + p.tags).any { it.contains(query.trim(), ignoreCase = true) } }
                                .let { list -> when (order) {
                                    ProjectSort.NAME -> list.sortedBy { it.name.lowercase() }
                                    ProjectSort.PRIORITY -> list.sortedByDescending { it.priority.ordinal }
                                    ProjectSort.CUSTOM -> list.sortedWith(compareBy<Project> { it.sortOrder }.thenBy { it.name.lowercase() })
                                    ProjectSort.RECENT -> list
                                } }.toList()
                        }
                        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            item("controls") {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ProjectSearch(query, "Pesquisar projetos") { query = it }
                                    ProjectNavRow("Filtros e ordenação", listOf(view, category, tag,
                                        order.label).filter(String::isNotBlank).joinToString(" · ")) {
                                        listPage = ProjectListPage.FILTERS
                                    }
                                    if (all.any { !it.archived }) ProjectNavRow("Projetos mais ativos", "Consulte a atividade das tarefas") {
                                        listPage = ProjectListPage.RANKING
                                    }
                                    VexSectionLabel("Seus projetos", "${filtered.size} na lista")
                                }
                            }
                            if (filtered.isEmpty()) item("empty") {
                                if (all.isEmpty()) VexEmptyState("Nenhum projeto cadastrado",
                                    "Crie um projeto para organizar tarefas, anotações e links.", action = {
                                        Button(onClick = { editor = ProjectEditor.Overview(Project()) }) { Text("Criar projeto") }
                                    })
                                else VexEmptyState("Nenhum projeto encontrado", "Tente outro termo ou ajuste os filtros.")
                            }
                            items(filtered, key = { "project:${it.id}" }) { project ->
                                val summary = listOf(project.category, project.version, project.status,
                                    project.priority.label + " prioridade",
                                    project.tags.takeIf { it.isNotEmpty() }?.joinToString(" · ").orEmpty())
                                    .filter(String::isNotBlank).joinToString(" · ")
                                ProjectNavRow(listOf(project.icon, project.name).filter(String::isNotBlank).joinToString(" "),
                                    listOf(summary, project.description).filter(String::isNotBlank).joinToString("\n"),
                                    onClick = { pickProject(project.id) })
                            }
                        }
                    }
                    else -> {
                        var entriesReload by remember(current.id) { mutableIntStateOf(0) }
                        val entryFlow = remember(current.id, store, entriesReload) {
                            store.entries(current.id).map<List<ProjectEntry>, Result<List<ProjectEntry>>> { Result.success(it) }
                                .catch { emit(Result.failure(it)) }
                        }
                        val entryResult by key(current.id, entriesReload) {
                            entryFlow.collectAsStateWithLifecycle(initialValue = null)
                        }
                        val entries = entryResult?.getOrNull()
                        val tasks = remember(entries) { entries.orEmpty().filter { it.kind == EntryKind.TASK } }
                        val repo = GithubRepo.projectLink(current.repository)
                        when (page) {
                            ProjectPage.OVERVIEW -> {
                                VexScreenHeader(current.name, if (current.archived) "Projeto arquivado" else "Visão geral do projeto", ::back) {
                                    IconButton(enabled = !running, onClick = { editor = ProjectEditor.Overview(current) }) {
                                        Icon(Icons.Default.Edit, "Editar projeto")
                                    }
                                    ProjectActions(current, !running,
                                        favorite = { perform({ store.save(current.copy(favorite = !current.favorite)) }) },
                                        archive = {
                                            confirmation = (if (current.archived) "Restaurar projeto?" else "Arquivar projeto?") to
                                                { store.save(current.copy(archived = !current.archived)) }
                                        },
                                        delete = {
                                            confirmation = "Excluir projeto e todos os seus itens? Esta ação não pode ser desfeita." to
                                                { store.deleteProject(current.id); selected = null; focusedEntry = null }
                                        },
                                    )
                                }
                                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    item("summary") {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            VexSectionLabel("Sobre o projeto")
                                            if (current.description.isNotBlank()) Text(current.description, style = MaterialTheme.typography.bodyLarge)
                                            ProjectMeta("Categoria", current.category)
                                            ProjectMeta("Linguagem", current.language)
                                            ProjectMeta("Tecnologia", current.technology)
                                            ProjectMeta("Versão", current.version)
                                            ProjectMeta("Status", current.status)
                                            ProjectMeta("Prioridade", current.priority.label)
                                            ProjectMeta("Tags", current.tags.joinToString(" · "))
                                            ProjectMeta("Criado em", DateFormat.getDateInstance().format(Date(current.created)))
                                            if (current.website.isNotBlank()) TextButton(onClick = { open(current.website) }) { Text("Site oficial") }
                                            if (current.repository.isNotBlank() && repo == null) {
                                                TextButton(onClick = { open(current.repository) }) { Text("Abrir repositório") }
                                            }
                                        }
                                    }
                                    item("project-sections") { VexSectionLabel("Área de trabalho") }
                                    item("all-items") {
                                        ProjectNavRow("Todos os itens", "Pesquise no conteúdo do projeto") { pickEntries(null) }
                                    }
                                    items(EntryKind.entries, key = { "kind:${it.name}" }) { kind ->
                                        val count = entries?.count { it.kind == kind }
                                        ProjectNavRow(kind.sectionName, count?.let { "$it no projeto" }) { pickEntries(kind) }
                                    }
                                    item("task-activity") {
                                        val pending = tasks.count { it.status != TaskStatus.DONE }
                                        ProjectNavRow("Atividade das tarefas", entries?.let { "$pending pendentes" }) {
                                            page = ProjectPage.TASK_ACTIVITY
                                        }
                                    }
                                    if (repo != null) item("repository") {
                                        ProjectNavRow("Repositório GitHub", repo.fullName) { page = ProjectPage.REPOSITORY }
                                    }
                                }
                            }
                            ProjectPage.ENTRIES -> {
                                VexScreenHeader(entryKind?.sectionName ?: "Itens do projeto", current.name, ::back) {
                                    var addOpen by remember { mutableStateOf(false) }
                                    Box {
                                        IconButton(enabled = !running, onClick = {
                                            entryKind?.let { editor = ProjectEditor.Entry(ProjectEntry(projectId = current.id, kind = it)) }
                                                ?: run { addOpen = true }
                                        }) { Icon(Icons.Default.Add, "Adicionar item") }
                                        DropdownMenu(addOpen, { addOpen = false }) {
                                            EntryKind.entries.forEach { kind ->
                                                DropdownMenuItem({ Text(kind.label) }, onClick = {
                                                    addOpen = false
                                                    editor = ProjectEditor.Entry(ProjectEntry(projectId = current.id, kind = kind))
                                                })
                                            }
                                        }
                                    }
                                }
                                val filtered = remember(entries, focusedEntry, entryKind, taskStatus, entryQuery) {
                                    entries.orEmpty().filter { entry ->
                                        focusedEntry?.let { entry.id == it } ?: (
                                            (entryKind == null || entry.kind == entryKind) &&
                                            (taskStatus == null || (entry.kind == EntryKind.TASK && entry.status == taskStatus)) &&
                                            listOf(entry.title, entry.body, entry.url).any {
                                                it.contains(entryQuery.trim(), ignoreCase = true)
                                            })
                                    }
                                }
                                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    item("entry-search") {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            if (focusedEntry != null) {
                                                TextButton(onClick = { pickEntries(null) }) { Text("Mostrar todos os itens") }
                                            } else {
                                                ProjectSearch(entryQuery, "Pesquisar nestes itens") { entryQuery = it }
                                                if (entryKind == null || entryKind == EntryKind.TASK) {
                                                    Pick(taskStatus?.label ?: if (entryKind == null) "Todos os itens" else "Todos os status",
                                                        listOf("" to if (entryKind == null) "Todos os itens" else "Todos os status") +
                                                            TaskStatus.entries.map { it.name to it.label }) {
                                                        taskStatus = TaskStatus.entries.firstOrNull { status -> status.name == it }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (entryResult == null) item("loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                    if (entryResult?.isFailure == true) item("error") {
                                        VexEmptyState("Itens indisponíveis", "Não foi possível carregar os itens do projeto.", action = {
                                            TextButton(onClick = { entriesReload++ }) { Text("Tentar novamente") }
                                        })
                                    }
                                    if (entries != null && filtered.isEmpty()) item("empty") {
                                        VexEmptyState("Nenhum item encontrado", "Adicione um item ou ajuste a pesquisa e os filtros.")
                                    }
                                    items(filtered, key = { "entry:${it.id}" }) { entry ->
                                        ProjectEntryRow(entry, !running, open = { open(entry.url) },
                                            complete = { perform({ store.save(entry.copy(status = TaskStatus.DONE)) }) },
                                            edit = { editor = ProjectEditor.Entry(entry) },
                                            delete = { confirmation = "Excluir este item?" to { store.deleteEntry(entry.id) } })
                                    }
                                }
                            }
                            ProjectPage.TASK_ACTIVITY -> {
                                VexScreenHeader("Atividade das tarefas", current.name, ::back)
                                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    when {
                                        entryResult?.isFailure == true -> VexEmptyState("Atividade indisponível",
                                            "Não foi possível carregar as tarefas.", action = {
                                                TextButton(onClick = { entriesReload++ }) { Text("Tentar novamente") }
                                            })
                                        entries == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                        else -> key(current.id) { TaskAnalytics(tasks) }
                                    }
                                }
                            }
                            ProjectPage.REPOSITORY -> {
                                VexScreenHeader("Repositório GitHub", current.name, ::back)
                                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (repo == null) VexEmptyState("Sem repositório", "Vincule um repositório ao editar o projeto.")
                                    else {
                                        if (onGitHub != null) ProjectNavRow("Consultar no GitHub", repo.fullName) {
                                            onGitHub(current.id, repo.fullName)
                                        }
                                        TextButton(onClick = { open(current.repository) }) { Text("Abrir no site do GitHub") }
                                        ProjectGithubPreview(repo)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmation?.let { (question, action) ->
        fun close() { confirmation = null; confirmationError = null }
        AlertDialog(onDismissRequest = { if (!running) close() }, title = { Text(question) },
            text = confirmationError?.let { message -> { Text(message, color = MaterialTheme.colorScheme.error) } },
            confirmButton = {
                TextButton(enabled = !running, onClick = {
                    confirmationError = null
                    perform(action, ::close) { confirmationError = it }
                }) { Text("Confirmar") }
            },
            dismissButton = { TextButton(enabled = !running, onClick = ::close) { Text("Cancelar") } })
    }
}

@Composable
private fun ProjectMeta(label: String, value: String) {
    if (value.isNotBlank()) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun ProjectSearch(value: String, label: String, change: (String) -> Unit) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) })
}

@Composable
private fun ProjectNavRow(title: String, subtitle: String?, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.heightIn(min = 56.dp).padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun ProjectActions(project: Project, enabled: Boolean, favorite: () -> Unit, archive: () -> Unit, delete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(enabled = enabled, onClick = { expanded = true }) { Icon(Icons.Default.MoreVert, "Opções do projeto") }
        DropdownMenu(expanded, { expanded = false }) {
            DropdownMenuItem({ Text(if (project.favorite) "Remover favorito" else "Favoritar") },
                onClick = { expanded = false; favorite() })
            DropdownMenuItem({ Text(if (project.archived) "Restaurar projeto" else "Arquivar projeto") },
                onClick = { expanded = false; archive() })
            DropdownMenuItem({ Text("Excluir projeto", color = MaterialTheme.colorScheme.error) },
                onClick = { expanded = false; delete() })
        }
    }
}

@Composable
private fun ProjectEntryRow(entry: ProjectEntry, enabled: Boolean, open: () -> Unit,
    complete: () -> Unit, edit: () -> Unit, delete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(entry.title, style = MaterialTheme.typography.titleMedium)
                    val description = if (entry.kind == EntryKind.TASK)
                        listOf(entry.status.label, entry.priority.label, entry.deadline).filter(String::isNotBlank)
                    else listOf(entry.kind.label)
                    Text((description + DateFormat.getDateInstance().format(Date(entry.created))).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box {
                    IconButton(enabled = enabled, onClick = { expanded = true }) {
                        Icon(Icons.Default.MoreVert, "Opções de ${entry.title}")
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        if (entry.kind == EntryKind.TASK && entry.status != TaskStatus.DONE) {
                            DropdownMenuItem({ Text("Concluir tarefa") }, onClick = { expanded = false; complete() })
                        }
                        DropdownMenuItem({ Text("Editar") }, onClick = { expanded = false; edit() })
                        DropdownMenuItem({ Text("Excluir", color = MaterialTheme.colorScheme.error) },
                            onClick = { expanded = false; delete() })
                    }
                }
            }
            if (entry.body.isNotBlank()) Text(entry.body, style = MaterialTheme.typography.bodyLarge)
            if (entry.url.isNotBlank()) TextButton(onClick = open) { Text("Abrir referência") }
        }
    }
}

@Composable
private fun ProjectForm(initial: Project, existing: Boolean, busy: Boolean, back: () -> Unit, save: (Project) -> Unit) {
    var value by remember(initial.id) { mutableStateOf(initial) }
    var tagsText by remember(initial.id) { mutableStateOf(initial.tags.joinToString(", ")) }
    var orderText by remember(initial.id) { mutableStateOf(initial.sortOrder.toString()) }
    val tags = remember(tagsText) { tagsText.split(',').map(String::trim).filter(String::isNotBlank).distinctBy { it.lowercase() } }
    val validTags = tags.size <= 32 && tags.none { it.length > 50 }
    val position = orderText.toIntOrNull()?.takeIf { it in 0..999999 }
    ProjectFormPage(if (existing) "Editar projeto" else "Novo projeto", "Dados gerais, organização e referências",
        value.name.isNotBlank() && validProjectUrl(value.website) && validProjectUrl(value.repository) && validTags && position != null,
        busy, back, { save(value.copy(tags = tags, sortOrder = checkNotNull(position))) }) {
        VexSectionLabel("Dados gerais")
        Field("Nome", value.name) { value = value.copy(name = it) }
        Field("Descrição", value.description, true) { value = value.copy(description = it) }
        Field("Ícone (texto ou emoji)", value.icon) { value = value.copy(icon = it.take(16)) }
        Field("Versão atual", value.version) { value = value.copy(version = it) }
        Field("Status", value.status) { value = value.copy(status = it) }
        VexSectionLabel("Organização")
        Field("Categoria", value.category) { value = value.copy(category = it) }
        Field("Tags separadas por vírgula", tagsText, error = !validTags) { tagsText = it }
        Field("Ordem personalizada (0–999999)", orderText, error = position == null) { orderText = it }
        Text("Prioridade", style = MaterialTheme.typography.labelLarge)
        Choice(value.priority.label, Priority.entries.map { it.label }) { label ->
            value = value.copy(priority = Priority.entries.first { it.label == label })
        }
        VexSectionLabel("Tecnologia e referências")
        Field("Linguagem", value.language) { value = value.copy(language = it) }
        Field("Tecnologia", value.technology) { value = value.copy(technology = it) }
        Field("URL do repositório", value.repository, error = !validProjectUrl(value.repository)) { value = value.copy(repository = it) }
        Field("Site oficial", value.website, error = !validProjectUrl(value.website)) { value = value.copy(website = it) }
    }
}

@Composable
private fun EntryForm(initial: ProjectEntry, busy: Boolean, back: () -> Unit, save: (ProjectEntry) -> Unit) {
    var value by remember(initial.id) { mutableStateOf(initial) }
    ProjectFormPage(initial.kind.label, "Detalhes do item", value.title.isNotBlank() && validProjectUrl(value.url) &&
        (value.kind != EntryKind.LINK || value.url.isNotBlank()) && validDeadline(value.deadline), busy, back, { save(value) }) {
        Field("Título", value.title) { value = value.copy(title = it) }
        Field("Descrição", value.body, true) { value = value.copy(body = it) }
        Field("URL da referência", value.url, error = !validProjectUrl(value.url)) { value = value.copy(url = it) }
        if (value.kind == EntryKind.TASK) {
            VexSectionLabel("Acompanhamento da tarefa")
            Text("Prioridade", style = MaterialTheme.typography.labelLarge)
            Choice(value.priority.label, Priority.entries.map { it.label }) { label ->
                value = value.copy(priority = Priority.entries.first { it.label == label })
            }
            Text("Status", style = MaterialTheme.typography.labelLarge)
            Choice(value.status.label, TaskStatus.entries.map { it.label }) { label ->
                value = value.copy(status = TaskStatus.entries.first { it.label == label })
            }
            Field("Prazo (AAAA-MM-DD)", value.deadline, error = !validDeadline(value.deadline)) { value = value.copy(deadline = it) }
        }
    }
}

@Composable
private fun ProjectFormPage(title: String, subtitle: String, valid: Boolean, busy: Boolean,
    back: () -> Unit, save: () -> Unit, content: @Composable () -> Unit) {
    VexScreenHeader(title, subtitle, back)
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        content()
        Button(enabled = valid && !busy, onClick = save, modifier = Modifier.fillMaxWidth()) { Text("Salvar") }
        TextButton(enabled = !busy, onClick = back, modifier = Modifier.fillMaxWidth()) { Text("Cancelar") }
    }
}

@Composable
private fun Choice(selected: String, options: List<String>, change: (String) -> Unit) =
    Pick(selected, options.map { it to it }, change)

@Composable
private fun Pick(selected: String, options: List<Pair<String, String>>, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("$selected ▾", maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEach { (id, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { expanded = false; change(id) })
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
    Choice(period, listOf("Todo período", "Últimos 7 dias", "Últimos 30 dias")) { period = it }
    if (visible.isEmpty()) {
        VexEmptyState("Sem atividade neste período", "Nenhuma tarefa foi criada ou concluída no período.")
        return
    }
    VexSectionLabel("Status atuais", "Tarefas criadas ou concluídas no período")
    val counts = remember(visible) { visible.groupingBy(ProjectEntry::status).eachCount() }
    TaskStatus.entries.forEach { status ->
        val count = counts[status] ?: 0
        Text("${status.label}: $count de ${visible.size}", style = MaterialTheme.typography.bodyLarge)
        LinearProgressIndicator(progress = { count.toFloat() / visible.size }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Field(label: String, value: String, multiline: Boolean = false, error: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) },
        singleLine = !multiline, maxLines = if (multiline) 5 else 1, isError = error)
}
