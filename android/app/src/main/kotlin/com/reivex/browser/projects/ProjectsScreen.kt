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
fun ProjectsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context.applicationContext) { ProjectsStore.get(context) }
    val projects by store.loadedProjects.collectAsState()
    val loadFailed by store.loadFailed.collectAsState()
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var view by rememberSaveable { mutableStateOf("Ativos") }
    var category by rememberSaveable { mutableStateOf("Todas") }
    var order by rememberSaveable { mutableStateOf("Recentes") }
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
            val filtered = remember(allProjects, view, category, query, order) {
                allProjects.asSequence()
                    .filter { when (view) {
                        "Ativos" -> !it.archived
                        "Arquivados" -> it.archived
                        "Favoritos" -> it.favorite
                        else -> true
                    } }
                    .filter { category == "Todas" || it.category == category }
                    .filter { p -> listOf(p.name, p.description, p.category, p.language, p.technology, p.repository, p.status)
                        .any { it.contains(query.trim(), ignoreCase = true) } }
                    .let { list -> if (order == "Nome") list.sortedBy { it.name.lowercase() } else list }
                    .toList()
            }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Pesquisar projetos") }, singleLine = true)
            FlowRow {
                Choice(view, listOf("Ativos", "Arquivados", "Favoritos", "Todos")) { view = it }
                Choice(category, listOf("Todas") + allProjects.map { it.category }.filter { it.isNotBlank() && it != "Todas" }.distinct().sorted()) { category = it }
                Choice(order, listOf("Recentes", "Nome")) { order = it }
            }
            if (filtered.isEmpty()) Text(if (allProjects.isEmpty()) "Nenhum projeto cadastrado." else "Nenhum projeto corresponde aos filtros.")
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filtered, key = Project::id) { p ->
                    Card(Modifier.fillMaxWidth().clickable { selected = p.id }) {
                        Column(Modifier.padding(12.dp)) {
                            Text(listOf(p.icon, p.name).filter(String::isNotBlank).joinToString(" "), style = MaterialTheme.typography.titleMedium)
                            val info = listOf(p.category, p.version, p.status).filter(String::isNotBlank).joinToString(" · ")
                            if (info.isNotEmpty()) Text(info)
                            if (p.description.isNotBlank()) Text(p.description, maxLines = 2)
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
                    if (entries != null) Text("${tasks.count { it.status == TaskStatus.DONE }} de ${tasks.size} tarefas concluídas")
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
        EditDialog(if (projects.orEmpty().any { it.id == initial.id }) "Editar projeto" else "Novo projeto",
            value.name.isNotBlank() && validProjectUrl(value.website) && validProjectUrl(value.repository),
            running, { editProject = null }, { perform({ store.save(value) }, { selected = value.id; editProject = null }) }) {
            Field("Nome", value.name) { value = value.copy(name = it) }
            Field("Descrição", value.description, true) { value = value.copy(description = it) }
            Field("Ícone (texto ou emoji)", value.icon) { value = value.copy(icon = it.take(16)) }
            Field("Categoria", value.category) { value = value.copy(category = it) }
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
private fun Choice(selected: String, options: List<String>, change: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text("$selected ▾") }
        DropdownMenu(expanded, { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { change(option); expanded = false })
            }
        }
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
