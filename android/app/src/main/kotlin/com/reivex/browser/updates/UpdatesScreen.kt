package com.reivex.browser.updates

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.ManageSearch
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.projects.Project
import com.reivex.browser.projects.ProjectsStore
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class UpdatePage { SOURCES, SOURCE, EDITOR, RELEASE, COMPARISON, PREFERENCES }
private const val CREATE_SOURCE = ""

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdatesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val repository = remember(context) { ReleaseRepository.get(context) }
    val statuses by repository.resolvedState.collectAsStateWithLifecycle()
    val savedStatuses by repository.state.collectAsStateWithLifecycle()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var page by rememberSaveable { mutableStateOf(UpdatePage.SOURCES) }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    var releaseId by rememberSaveable { mutableStateOf<Long?>(null) }
    var removing by rememberSaveable { mutableStateOf(false) }
    var confirmInstallation by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var alerts by remember(context) { mutableStateOf(ReleaseNotifications.isEnabled(context)) }
    val scope = rememberCoroutineScope()
    val sourcesScroll = rememberLazyListState()
    val formatter = remember { DateFormat.getDateTimeInstance() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (!it) message = "Notificações bloqueadas pelo Android. A verificação continua funcionando."
    }
    fun runOperation(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try { action() } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
                message = if (error is IllegalArgumentException) error.message ?: "Dados inválidos."
                else "Não foi possível concluir a operação."
            } finally { busy = false }
        }
    }
    LaunchedEffect(repository, reload) {
        loadFailed = false
        try {
            repository.load()
            loaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            loadFailed = true
        }
    }

    fun open(next: UpdatePage) {
        message = null
        menuOpen = false
        page = next
    }
    fun back() {
        if (page == UpdatePage.EDITOR && busy) return
        when (page) {
            UpdatePage.SOURCE, UpdatePage.PREFERENCES -> open(UpdatePage.SOURCES)
            UpdatePage.EDITOR -> open(if (sourceId == CREATE_SOURCE) UpdatePage.SOURCES else UpdatePage.SOURCE)
            UpdatePage.RELEASE -> open(UpdatePage.SOURCE)
            UpdatePage.COMPARISON -> open(UpdatePage.RELEASE)
            UpdatePage.SOURCES -> onBack()
        }
    }
    val shownStatuses = if (statuses.isEmpty()) savedStatuses else statuses
    val visibleSource = shownStatuses.firstOrNull { it.source.id == sourceId }
    val visibleRelease = visibleSource?.releases?.firstOrNull { it.id == releaseId }

    // Editor manages its own back affordance so its project picker closes first.
    BackHandler(enabled = page != UpdatePage.SOURCES && page != UpdatePage.EDITOR) { back() }
    if (page == UpdatePage.COMPARISON && visibleSource != null && visibleRelease != null) {
        ReleaseComparisonScreen(visibleSource, visibleRelease, ::back)
        return
    }
    if (page == UpdatePage.EDITOR) {
        val previous = savedStatuses.firstOrNull { it.source.id == sourceId }?.source
        if (sourceId == CREATE_SOURCE || previous != null) {
            key(sourceId) {
                ReleaseSourceEditor(previous, busy, message, ::back) { project, slug, tag, prerelease, projectId ->
                    runOperation {
                        val source = repository.saveSource(project, slug, tag, prerelease, previous?.id, projectId)
                        sourceId = source.id
                        open(UpdatePage.SOURCE)
                        repository.sync(source.id)
                    }
                }
            }
            return
        }
    }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        when (page) {
            UpdatePage.SOURCES -> {
                VexScreenHeader(title = "Atualizações", onBack = onBack) {
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Opções de atualizações")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("Preferências de verificação") }, leadingIcon = { Icon(Icons.Rounded.ManageSearch, contentDescription = null) },
                                onClick = { open(UpdatePage.PREFERENCES) })
                        }
                    }
                }
                LazyColumn(
                    Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth(), state = sourcesScroll,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                ) {
                    item(key = "commands") {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            VexSectionLabel("Origens monitoradas", "Acompanhe as versões publicadas em repositórios públicos do GitHub.")
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { sourceId = CREATE_SOURCE; open(UpdatePage.EDITOR) }, enabled = !busy && loaded) {
                                    Text("Adicionar origem")
                                }
                                OutlinedButton(onClick = { runOperation { repository.syncAll() } },
                                    enabled = !busy && shownStatuses.isNotEmpty()) { Text("Verificar agora") }
                            }
                            if (busy || (!loaded && !loadFailed)) LinearProgressIndicator(Modifier.fillMaxWidth())
                            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        }
                    }
                    if (loadFailed) item(key = "error") {
                        VexEmptyState("Origens indisponíveis", "Não foi possível ler as origens salvas.",
                            modifier = Modifier.padding(top = 16.dp),
                            action = { TextButton(onClick = { reload++ }) { Text("Tentar novamente") } })
                    } else if (loaded && savedStatuses.isEmpty()) item(key = "empty") {
                        VexEmptyState("Nenhuma origem cadastrada", "Adicione uma origem para acompanhar as releases de um projeto.",
                            modifier = Modifier.padding(top = 16.dp))
                    }
                    items(shownStatuses, key = { it.source.id }) { status ->
                        val source = status.source
                        val newer = status.releases.any { compareReleaseTag(it.tag, source.knownTag) == TagRelation.NEWER }
                        UpdateListRow(
                            title = source.project,
                            subtitle = if (newer) "${source.repository} · Nova versão" else source.repository,
                            onClick = { sourceId = source.id; open(UpdatePage.SOURCE) },
                        )
                    }
                }
            }
            UpdatePage.PREFERENCES -> {
                VexScreenHeader(title = "Preferências de verificação", onBack = ::back)
                Column(
                    Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    VexSectionLabel("Notificações", "A verificação em segundo plano depende das condições de rede e bateria.")
                    fun toggle(value: Boolean) {
                        alerts = value
                        ReleaseNotifications.setEnabled(context, value)
                        if (Build.VERSION.SDK_INT >= 33 && value) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(alerts, role = Role.Switch, onValueChange = ::toggle),
                        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Notificar novas versões comparáveis", modifier = Modifier.weight(1f))
                        Switch(checked = alerts, onCheckedChange = null)
                    }
                    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            UpdatePage.SOURCE -> {
                VexScreenHeader(title = "Origem de atualizações", onBack = ::back) {
                    if (visibleSource != null) Box {
                        IconButton(onClick = { menuOpen = true }, enabled = !busy) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "Opções da origem")
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("Editar origem") }, leadingIcon = { Icon(Icons.Rounded.Edit, contentDescription = null) }, onClick = { open(UpdatePage.EDITOR) })
                            DropdownMenuItem(text = { Text("Remover origem") }, leadingIcon = { Icon(Icons.Rounded.LinkOff, contentDescription = null) }, onClick = {
                                menuOpen = false
                                removing = true
                            })
                        }
                    }
                }
                if (visibleSource == null) {
                    if (!loaded && !loadFailed) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                        VexEmptyState("Origem indisponível", "A origem não está mais disponível na lista.", modifier = Modifier.padding(16.dp))
                    }
                } else {
                    val source = visibleSource.source
                    LazyColumn(
                        Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                    ) {
                        item(key = "source") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                VexSectionLabel(source.project, source.repository)
                                Text(when (visibleSource.projectLinkState) {
                                    ProjectLinkState.MANUAL -> "Origem manual"
                                    ProjectLinkState.LINKED -> "Projeto vinculado"
                                    ProjectLinkState.LOADING -> "Lendo vínculo com o projeto…"
                                    ProjectLinkState.MISSING -> "Projeto vinculado não encontrado. Edite a origem para desvincular ou escolher outro."
                                    ProjectLinkState.UNAVAILABLE -> "Não foi possível conferir o vínculo com o projeto local."
                                })
                                Text("Versão conhecida: ${source.knownTag.ifBlank { "não informada" }}")
                                if (visibleSource.lastAttempt > 0) Text("Última tentativa: ${formatter.format(Date(visibleSource.lastAttempt))}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (visibleSource.lastSuccess > 0) Text("Última verificação com sucesso: ${formatter.format(Date(visibleSource.lastSuccess))}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                visibleSource.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                OutlinedButton(onClick = { runOperation { repository.sync(source.id) } }, enabled = !busy) { Text("Verificar agora") }
                                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                            }
                        }
                        item(key = "history") {
                            VexSectionLabel("Histórico de versões", modifier = Modifier.padding(top = 24.dp, bottom = 6.dp))
                            if (visibleSource.releases.isEmpty()) Text(when {
                                visibleSource.lastSuccess > 0 -> "Nenhuma release no histórico com o filtro atual."
                                visibleSource.error != null -> "Histórico indisponível."
                                else -> "Ainda não verificado."
                            })
                        }
                        items(visibleSource.releases, key = { it.id }) { release ->
                            UpdateListRow(
                                title = release.tag,
                                subtitle = listOfNotNull(
                                    "Pré-release".takeIf { release.prerelease },
                                    "Mais recente".takeIf { compareReleaseTag(release.tag, source.knownTag) == TagRelation.NEWER },
                                    "Aberta".takeIf { release.opened },
                                    "Instalação confirmada".takeIf { release.installationConfirmed },
                                    release.publishedAt.take(10).takeIf { it.isNotBlank() },
                                ).joinToString(" · ").takeIf { it.isNotBlank() },
                                onClick = { releaseId = release.id; open(UpdatePage.RELEASE) },
                            )
                        }
                    }
                }
            }
            UpdatePage.RELEASE -> {
                VexScreenHeader(title = "Detalhes da versão", onBack = ::back)
                Column(
                    Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (visibleSource == null || visibleRelease == null) {
                        if (!loaded && !loadFailed) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                            VexEmptyState("Versão indisponível", "A versão não está mais no histórico desta origem.")
                        }
                    } else {
                        val source = visibleSource.source
                        val release = visibleRelease
                        VexSectionLabel(release.title, "${source.repository} · ${release.tag}")
                        if (release.publishedAt.isNotBlank()) Text("Publicação: ${release.publishedAt.take(10)}")
                        if (compareReleaseTag(release.tag, source.knownTag) == TagRelation.UNCOMPARABLE) {
                            Text("Não foi possível comparar esta tag com a versão conhecida.")
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = !busy, onClick = { runOperation {
                                context.startActivity(Intent(Intent.ACTION_VIEW, officialReleaseUri(source, release)))
                                repository.markOpened(source.id, release.id)
                                open(UpdatePage.SOURCE)
                            } }) { Text("Abrir no GitHub") }
                            if (visibleSource.releases.any { it.tag != release.tag }) {
                                OutlinedButton(onClick = { open(UpdatePage.COMPARISON) }) { Text("Comparar versões") }
                            }
                        }
                        if (release.installationConfirmed) Text("Instalação confirmada")
                        else TextButton(onClick = { confirmInstallation = true }, enabled = !busy) { Text("Marcar como instalada") }
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        VexSectionLabel("Notas da versão", modifier = Modifier.padding(top = 8.dp))
                        Text(release.notes.ifBlank { "Sem notas de release." })
                        if (release.assets.isNotEmpty()) VexSectionLabel("Arquivos publicados", modifier = Modifier.padding(top = 8.dp))
                        release.assets.forEach { Text("${it.name} · ${android.text.format.Formatter.formatFileSize(context, it.size)}") }
                    }
                }
            }
            UpdatePage.EDITOR, UpdatePage.COMPARISON -> {
                VexScreenHeader(title = "Atualizações", onBack = ::back)
                if (!loaded && !loadFailed) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                    VexEmptyState("Conteúdo indisponível", "Volte para escolher uma origem ou versão disponível.", modifier = Modifier.padding(16.dp))
                }
            }
        }
    }
    if (removing && visibleSource != null && page == UpdatePage.SOURCE) {
        AlertDialog(onDismissRequest = { removing = false }, title = { Text("Remover essa origem?") },
            text = { Text("O histórico dessa origem será removido desta lista.") },
            confirmButton = { TextButton({
                removing = false
                runOperation { repository.removeSource(visibleSource.source.id); open(UpdatePage.SOURCES) }
            }) { Text("Remover") } },
            dismissButton = { TextButton({ removing = false }) { Text("Cancelar") } })
    }
    if (confirmInstallation && page == UpdatePage.RELEASE && visibleSource != null && visibleRelease != null) {
        val source = visibleSource.source
        val release = visibleRelease
        AlertDialog(
            onDismissRequest = { confirmInstallation = false }, title = { Text("Confirma que já instalou esta versão?") },
            text = { Text(if (source.projectId == null)
                "O ReiVex não instala nem verifica o APK. Esta ação atualiza a versão conhecida para ${release.tag}."
                else "O ReiVex não instala nem verifica o APK. Esta ação registra sua confirmação sem alterar a versão do projeto.") },
            confirmButton = { TextButton({
                confirmInstallation = false
                runOperation { repository.confirmInstalled(source.id, release.id) }
            }) { Text("Confirmar instalação") } },
            dismissButton = { TextButton({ confirmInstallation = false }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun UpdateListRow(title: String, subtitle: String?, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (subtitle == null) null else ({ Text(subtitle) }),
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
    )
    HorizontalDivider()
}

@Composable
private fun ReleaseSourceEditor(
    previous: ReleaseSource?, busy: Boolean, message: String?, onBack: () -> Unit,
    onSave: (String, String, String, Boolean, String?) -> Unit,
) {
    val context = LocalContext.current
    val projectStore = remember(context) { ProjectsStore.get(context) }
    val projects by projectStore.loadedProjects.collectAsStateWithLifecycle()
    val projectsFailed by projectStore.loadFailed.collectAsStateWithLifecycle()
    var project by rememberSaveable { mutableStateOf(previous?.project.orEmpty()) }
    var projectId by rememberSaveable { mutableStateOf(previous?.projectId) }
    var showProjects by rememberSaveable { mutableStateOf(false) }
    val selected = projects?.firstOrNull { it.id == projectId }
    var slug by rememberSaveable { mutableStateOf(previous?.repository.orEmpty()) }
    var tag by rememberSaveable { mutableStateOf(previous?.knownTag.orEmpty()) }
    var prerelease by rememberSaveable { mutableStateOf(previous?.includePrerelease ?: false) }
    val formScroll = rememberScrollState()
    fun back() { if (showProjects) showProjects = false else onBack() }
    BackHandler { back() }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (showProjects) {
            VexScreenHeader(title = "Vincular projeto", onBack = ::back)
            LazyColumn(
                Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            ) {
                item(key = "manual") {
                    OutlinedButton(onClick = {
                        selected?.let { local ->
                            project = local.name.take(100)
                            tag = local.version.take(200)
                        }
                        projectId = null
                        showProjects = false
                    }) { Text("Usar origem manual") }
                }
                when {
                    projectsFailed -> item(key = "failed") { Text("Não foi possível ler os projetos locais.") }
                    projects == null -> item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    projects.orEmpty().isEmpty() -> item(key = "empty") {
                        VexEmptyState("Nenhum projeto cadastrado", "Você pode acompanhar um repositório como origem manual.",
                            modifier = Modifier.padding(top = 16.dp))
                    }
                }
                items(projects.orEmpty(), key = Project::id) { local ->
                    UpdateListRow(
                        title = local.name,
                        subtitle = listOfNotNull(local.category.takeIf { it.isNotBlank() }, "Arquivado".takeIf { local.archived })
                            .joinToString(" · ").takeIf { it.isNotBlank() },
                        onClick = {
                            projectId = local.id
                            project = local.name.take(100)
                            if (slug.isBlank()) extractGitHubRepository(local.repository)?.let { slug = it }
                            showProjects = false
                        },
                    )
                }
            }
        } else {
            VexScreenHeader(title = if (previous == null) "Adicionar origem" else "Editar origem",
                onBack = if (busy) null else ::back)
            Column(
                Modifier.widthIn(max = 760.dp).fillMaxWidth().imePadding().verticalScroll(formScroll).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VexSectionLabel("Identificação", "Use um repositório público no GitHub no formato dono/repositório.")
                OutlinedButton(onClick = { showProjects = true }, enabled = !busy) {
                    Text(selected?.name ?: if (projectId == null) "Vincular projeto local (opcional)" else "Alterar vínculo do projeto")
                }
                if (projectId == null) {
                    OutlinedTextField(project, { project = it }, Modifier.fillMaxWidth(), label = { Text("Nome do projeto") },
                        singleLine = true, enabled = !busy)
                    OutlinedTextField(tag, { tag = it }, Modifier.fillMaxWidth(), label = { Text("Versão conhecida (opcional)") },
                        singleLine = true, enabled = !busy)
                } else if (selected != null) {
                    Text("Versão em Projetos: ${selected.version.ifBlank { "não informada" }}")
                } else {
                    Text(if (projects == null && !projectsFailed) "Lendo projetos…" else
                        "Vínculo indisponível. Selecione outro projeto ou escolha origem manual.")
                }
                val validRepo = ReleaseSource.validRepo(slug.trim())
                val invalidFormat = slug.isNotBlank() && !validRepo
                OutlinedTextField(
                    slug, { slug = it }, Modifier.fillMaxWidth(), label = { Text("dono/repositório") },
                    singleLine = true, enabled = !busy, isError = invalidFormat,
                    supportingText = if (invalidFormat) ({ Text("Use somente dono/repositório.") }) else null,
                )
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(prerelease, enabled = !busy, role = Role.Checkbox) { prerelease = it },
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(prerelease, onCheckedChange = null, enabled = !busy)
                    Text("Incluir pré-releases")
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(
                    onClick = { onSave(project, slug, tag, prerelease, projectId) },
                    enabled = !busy && validRepo && tag.length <= 200 &&
                        (if (projectId == null) project.isNotBlank() && project.length <= 100 else selected != null),
                ) { Text("Salvar origem") }
            }
        }
    }
}
