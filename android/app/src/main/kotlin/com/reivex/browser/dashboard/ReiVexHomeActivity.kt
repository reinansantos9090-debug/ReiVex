package com.reivex.browser.dashboard

import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.R
import com.reivex.browser.downloads.DownloadBrowserActivity
import com.reivex.browser.activity.ActivityRepository
import com.reivex.browser.activity.ActivityScreen
import com.reivex.browser.portability.DashboardLayoutPreferences
import com.reivex.browser.github.GithubScreen
import com.reivex.browser.github.GithubDashboardCountsDialog
import com.reivex.browser.github.rememberGithubDashboardCountsCardState
import com.reivex.browser.updates.ReleaseRepository
import com.reivex.browser.updates.UpdatesScreen
import com.reivex.browser.updates.TagRelation
import com.reivex.browser.updates.compareReleaseTag
import com.reivex.browser.portability.BackupScreen
import com.reivex.browser.portability.ProjectsPortableBackupSource
import com.reivex.browser.settings.PlatformSettingsScreen
import kotlinx.coroutines.flow.catch
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.DownloadState
import com.reivex.browser.downloads.DownloadsActivity
import com.reivex.browser.downloads.DownloadBatchScreen
import com.reivex.browser.downloads.TransferCenterScreen
import com.reivex.browser.projects.ProjectsScreen
import com.reivex.browser.projects.ProjectsStore
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ReiVexHomeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            ReiVexComposeTheme {
                ReiVexShell(
                    openDownloads = { startActivity(Intent(this, DownloadsActivity::class.java)) },
                    openBrowser = { startActivity(Intent(this, DownloadBrowserActivity::class.java)) },
                    openFiles = {
                        startActivity(Intent(this, DownloadsActivity::class.java)
                            .putExtra(DownloadsActivity.EXTRA_FILES_ONLY, true))
                    },
                )
            }
        }
    }
}

internal enum class Destination(val label: String, val icon: ImageVector) {
    HOME("Início", Icons.Filled.Dashboard),
    DOWNLOADS("Downloads", Icons.Filled.Download),
    BROWSER("Navegador", Icons.Filled.Language),
    FILES("Arquivos", Icons.Filled.FolderOpen),
    TRANSFER("Central da fila", Icons.Filled.Speed),
    BATCH("Importar links", Icons.Filled.PlaylistAdd),
    LEGACY("Recursos anteriores", Icons.Filled.Folder),
    LEGACY_DASHBOARD("Painel anterior", Icons.Filled.Dashboard),
    LEGACY_ACTIVITY("Histórico anterior", Icons.Filled.History),
    PROJECTS("Projetos", Icons.Filled.Folder),
    GITHUB("GitHub", Icons.Filled.Code),
    ACTIVITY("Atividades", Icons.Filled.History),
    UPDATES("Atualizações", Icons.Filled.SystemUpdate),
    SETTINGS("Configurações", Icons.Filled.Settings),
    SEARCH("Busca global", Icons.Filled.Search),
    BACKUP("Backup", Icons.Filled.Backup),
    MORE("Mais", Icons.Filled.MoreHoriz),
    CUSTOMIZE("Personalizar painel", Icons.Filled.Settings),
}

internal fun selectedPrimaryRoute(route: Destination): Destination = when (route) {
    Destination.HOME, Destination.DOWNLOADS, Destination.BROWSER, Destination.FILES -> route
    else -> Destination.MORE
}

internal fun shellParentRoute(
    route: Destination,
    hasProjectOrigin: Boolean,
    searchParent: Destination,
    toolParent: Destination? = null,
): Destination = when (route) {
    Destination.BACKUP -> Destination.SETTINGS
    Destination.GITHUB -> if (hasProjectOrigin) Destination.PROJECTS else toolParent ?: Destination.LEGACY
    Destination.PROJECTS, Destination.UPDATES, Destination.LEGACY_DASHBOARD,
    Destination.LEGACY_ACTIVITY -> Destination.LEGACY
    Destination.ACTIVITY, Destination.BATCH, Destination.TRANSFER -> toolParent ?: Destination.MORE
    Destination.LEGACY -> Destination.SETTINGS
    Destination.CUSTOMIZE -> Destination.LEGACY_DASHBOARD
    Destination.SETTINGS -> Destination.MORE
    Destination.SEARCH -> searchParent
    else -> Destination.HOME
}

private val primaryRoutes = listOf(Destination.HOME, Destination.DOWNLOADS, Destination.BROWSER,
    Destination.FILES, Destination.MORE)

@Composable
private fun ReiVexShell(openDownloads: () -> Unit, openBrowser: () -> Unit, openFiles: () -> Unit) {
    var destination by rememberSaveable { mutableStateOf(Destination.HOME) }
    var searchParent by rememberSaveable { mutableStateOf(Destination.HOME) }
    var toolParent by rememberSaveable { mutableStateOf<Destination?>(null) }
    var projectTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var entryTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var githubTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val holder = rememberSaveableStateHolder()
    val context = LocalContext.current

    fun route(next: Destination) {
        if (destination == next) return
        when (next) {
            Destination.DOWNLOADS -> openDownloads()
            Destination.BROWSER -> openBrowser()
            Destination.FILES -> openFiles()
            else -> {
                if (next == Destination.PROJECTS) { projectTarget = null; entryTarget = null }
                if (next == Destination.GITHUB) githubTarget = null
                if (next == Destination.SEARCH) searchParent = destination
                toolParent = if (next in setOf(Destination.GITHUB, Destination.ACTIVITY, Destination.BATCH, Destination.TRANSFER)) {
                    destination.takeIf { it in setOf(Destination.HOME, Destination.MORE, Destination.SETTINGS,
                        Destination.SEARCH, Destination.LEGACY_DASHBOARD, Destination.LEGACY) }
                } else null
                destination = next
            }
        }
    }
    fun goBack() {
        val target = shellParentRoute(destination, githubTarget != null, searchParent, toolParent)
        if (destination == Destination.GITHUB) githubTarget = null
        destination = target
    }
    BackHandler(enabled = destination != Destination.HOME, onBack = ::goBack)

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val rail = maxWidth >= 720.dp
            val labels = maxWidth >= 360.dp && androidx.compose.ui.platform.LocalDensity.current.fontScale < 1.3f
            val active = selectedPrimaryRoute(destination)
            val body: @Composable (Modifier) -> Unit = { modifier ->
                AnimatedContent(
                    targetState = destination, modifier = modifier,
                    // Both pages have an opaque AMOLED background. Keep the frame size constant.
                    transitionSpec = {
                        val forward = if (targetState == shellParentRoute(initialState, false, searchParent)) -1 else 1
                        (fadeIn(tween(160)) + slideInHorizontally(tween(180)) { it / 35 * forward })
                            .togetherWith(fadeOut(tween(110)) + slideOutHorizontally(tween(150)) { -it / 45 * forward })
                            .using(SizeTransform(clip = true) { _, _ -> tween(0) })
                    },
                    label = "ReiVex page",
                ) { page ->
                    holder.SaveableStateProvider(page.name) {
                        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                            when (page) {
                                Destination.HOME -> DownloadFocusHub(go = ::route)
                                Destination.MORE -> ToolDirectory(onBack = ::goBack, go = ::route)
                                Destination.TRANSFER -> TransferCenterScreen(onBack = ::goBack)
                                Destination.BATCH -> DownloadBatchScreen(onBack = ::goBack)
                                Destination.LEGACY -> LegacyDirectory(onBack = ::goBack, go = ::route)
                                Destination.LEGACY_DASHBOARD -> Dashboard(
                                    active = destination == Destination.LEGACY_DASHBOARD, go = ::route,
                                )
                                Destination.CUSTOMIZE -> DashboardPersonalization(onBack = ::goBack)
                                Destination.PROJECTS -> ProjectsScreen(
                                    onBack = ::goBack, initialProjectId = projectTarget, initialEntryId = entryTarget,
                                    onGitHub = { projectId, repository ->
                                        projectTarget = projectId; entryTarget = null
                                        toolParent = null
                                        githubTarget = repository; destination = Destination.GITHUB
                                    },
                                )
                                Destination.GITHUB -> GithubScreen(onBack = ::goBack, projectRepository = githubTarget)
                                Destination.ACTIVITY -> ActivityScreen(onBack = ::goBack, downloadsOnly = true)
                                Destination.LEGACY_ACTIVITY -> ActivityScreen(onBack = ::goBack)
                                Destination.UPDATES -> UpdatesScreen(onBack = ::goBack)
                                Destination.SEARCH -> ReiVexGlobalSearch(
                                    onBack = ::goBack,
                                    onProject = { projectId, entryId ->
                                        projectTarget = projectId; entryTarget = entryId; destination = Destination.PROJECTS
                                    },
                                    onGitHub = { route(Destination.GITHUB) },
                                )
                                Destination.BACKUP -> {
                                    val backup = remember(context) { ProjectsPortableBackupSource(ProjectsStore.get(context)) }
                                    BackupScreen(backup, onBack = ::goBack)
                                }
                                Destination.SETTINGS -> PlatformSettingsScreen(
                                    onBack = ::goBack, onLegacy = { route(Destination.LEGACY) },
                                    onActivity = { route(Destination.ACTIVITY) },
                                    onBackup = { route(Destination.BACKUP) },
                                )
                                else -> Unit // The real Browser and Downloads Activities retain their own lifecycle.
                            }
                        }
                    }
                }
            }
            val colors = NavigationBarItemDefaults.colors(
                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                selectedTextColor = MaterialTheme.colorScheme.primary,
                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (rail) {
                Row(Modifier.fillMaxSize()) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.background) {
                        primaryRoutes.forEach { entry ->
                            NavigationRailItem(
                                selected = active == entry, onClick = { route(entry) },
                                icon = { Icon(entry.icon, contentDescription = entry.label) },
                                label = { Text(entry.label) },
                                colors = NavigationRailItemDefaults.colors(
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                ),
                            )
                        }
                    }
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    body(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    body(Modifier.weight(1f).fillMaxWidth())
                    // More is a route, not a sheet. Search/backup/customization are focused
                    // tasks and return via the same toolbar and platform Back behavior.
                    if (destination !in setOf(Destination.SEARCH, Destination.BACKUP, Destination.CUSTOMIZE, Destination.BATCH)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NavigationBar(containerColor = MaterialTheme.colorScheme.background, tonalElevation = 0.dp) {
                            primaryRoutes.forEach { entry ->
                                NavigationBarItem(
                                    selected = active == entry, onClick = { route(entry) },
                                    icon = { Icon(entry.icon, contentDescription = if (labels) null else entry.label) },
                                    label = if (labels) ({ Text(entry.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }) else null,
                                    colors = colors,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolDirectory(onBack: () -> Unit, go: (Destination) -> Unit) = Directory(
    title = "Ferramentas",
    subtitle = "Controles e utilitários de download",
    tools = listOf(
        Destination.BATCH to "Cole ou importe um arquivo de texto com vários links",
        Destination.TRANSFER to "Acompanhe transferências, pausas e falhas",
        Destination.ACTIVITY to "Consulte o histórico das operações",
        Destination.SETTINGS to "Conexões, rede, armazenamento e privacidade",
    ),
    onBack = onBack, go = go,
)

@Composable
private fun LegacyDirectory(onBack: () -> Unit, go: (Destination) -> Unit) = Directory(
    title = "Recursos anteriores",
    subtitle = "Seus projetos, vínculos e preferências foram preservados.",
    tools = listOf(
        Destination.PROJECTS to "Projetos, tarefas, documentos e anotações",
        Destination.GITHUB to "Conta e repositórios vinculados",
        Destination.UPDATES to "Fontes e versões acompanhadas anteriormente",
        Destination.LEGACY_DASHBOARD to "Painel e personalização da plataforma anterior",
        Destination.LEGACY_ACTIVITY to "Histórico completo e monitoramento anterior",
        Destination.SEARCH to "Busca nos recursos anteriores",
    ),
    onBack = onBack, go = go,
)

@Composable
private fun Directory(
    title: String, subtitle: String, tools: List<Pair<Destination, String>>,
    onBack: () -> Unit, go: (Destination) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { VexScreenHeader(title, subtitle, onBack = onBack) }
        items(tools, key = { it.first.name }) { (entry, description) ->
            ListItem(
                headlineContent = { Text(entry.label, style = MaterialTheme.typography.titleMedium) },
                supportingContent = { Text(description, style = MaterialTheme.typography.bodyMedium) },
                leadingContent = { Icon(entry.icon, null) },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { go(entry) },
            )
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

private data class CardData(
    val card: DashboardCard,
    val title: String,
    val summary: String,
    val details: String,
    val icon: ImageVector,
    val destination: Destination,
    val action: (() -> Unit)? = null,
)

private fun DashboardShortcut.target(): Destination = when (this) {
    DashboardShortcut.DOWNLOADS -> Destination.DOWNLOADS
    DashboardShortcut.BROWSER -> Destination.BROWSER
    DashboardShortcut.PROJECTS -> Destination.PROJECTS
    DashboardShortcut.GITHUB -> Destination.GITHUB
    DashboardShortcut.ACTIVITY -> Destination.ACTIVITY
    DashboardShortcut.UPDATES -> Destination.UPDATES
    DashboardShortcut.SETTINGS -> Destination.SETTINGS
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Dashboard(active: Boolean, go: (Destination) -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context.applicationContext) { DashboardLayoutPreferences(context.applicationContext) }
    var layout by remember(prefs) { mutableStateOf(prefs.read()) }
    var shortcuts by remember(prefs) { mutableStateOf(prefs.readShortcuts()) }
    LaunchedEffect(active, prefs) {
        if (active) {
            layout = prefs.read()
            shortcuts = prefs.readShortcuts()
        }
    }
    val downloads by DownloadSnapshots.items.collectAsStateWithLifecycle()
    val projectStore = remember(context) { ProjectsStore.get(context) }
    val projects by projectStore.summaries.collectAsStateWithLifecycle()
    val projectError by projectStore.loadFailed.collectAsStateWithLifecycle()
    val activities by remember(context) { ActivityRepository.get(context).observe().catch { emit(emptyList()) } }
        .collectAsStateWithLifecycle(initialValue = null)
    val releases = remember(context) { ReleaseRepository.get(context) }
    val sources by releases.resolvedState.collectAsStateWithLifecycle()
    LaunchedEffect(releases) { runCatching { releases.load() } }
    var downloadDataReady by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        withContext(Dispatchers.IO) { DownloadSnapshots.refresh(context.applicationContext) }
        downloadDataReady = true
    }
    val working = downloads.count { it.state == "DOWNLOADING" }
    val queued = downloads.count { it.state in DownloadState.pending && it.state != "DOWNLOADING" }
    val completed = downloads.count { it.state == "COMPLETE" }
    val speed = downloads.asSequence().filter { it.state == "DOWNLOADING" }
        .sumOf { it.json.optLong("speed", 0L).coerceIn(0L, 8_000_000_000L) }
    val speedLabel = if (speed > 0L) Formatter.formatShortFileSize(context, speed) + "/s" else "Sem medição de velocidade"
    val githubCounts = rememberGithubDashboardCountsCardState()
    var showGithubCounts by rememberSaveable { mutableStateOf(false) }
    val rows = mapOf(
        DashboardCard.DOWNLOADS to CardData(
            DashboardCard.DOWNLOADS, "Downloads",
            if (!downloadDataReady) "Lendo a fila…" else if (downloads.isEmpty()) "Nenhum download"
            else "$working baixando · $completed concluídos",
            if (!downloadDataReady) "Aguardando a fila" else "$queued na fila ou em preparação · $speedLabel",
            Destination.DOWNLOADS.icon, Destination.DOWNLOADS,
        ),
        DashboardCard.PROJECTS to CardData(
            DashboardCard.PROJECTS, "Projetos",
            projects?.let { if (it.total == 0) "Nenhum projeto" else "${it.active} ativos · ${it.archived} arquivados" }
                ?: if (projectError) "Não foi possível ler os projetos" else "Carregando projetos…",
            projects?.let { "${it.pendingTasks} tarefas pendentes" } ?: "Abra Projetos para tentar novamente.",
            Destination.PROJECTS.icon, Destination.PROJECTS,
        ),
        DashboardCard.ACTIVITY to CardData(
            DashboardCard.ACTIVITY, "Atividades", activities?.let { "${it.count { event -> !event.isRead }} não lidas" }
                ?: "Lendo o histórico…", activities?.firstOrNull()?.title ?: "Ainda não há atividades registradas.",
            Destination.ACTIVITY.icon, Destination.ACTIVITY,
        ),
        DashboardCard.UPDATES to CardData(
            DashboardCard.UPDATES, "Atualizações", when {
                sources.isEmpty() -> "Nenhuma fonte configurada"
                sources.any { it.error != null } -> "Há verificações com erro"
                sources.none { it.lastSuccess > 0 } -> "Nenhuma verificação concluída"
                else -> "${sources.count { source -> source.releases.any { compareReleaseTag(it.tag, source.source.knownTag) == TagRelation.NEWER } }} fonte(s) com nova versão"
            }, "Consulte as fontes e a última verificação no módulo.",
            Destination.UPDATES.icon, Destination.UPDATES,
        ),
        DashboardCard.GITHUB_COUNTS to CardData(
            DashboardCard.GITHUB_COUNTS, "GitHub público", githubCounts.summary, githubCounts.details,
            Destination.GITHUB.icon, Destination.GITHUB,
            action = { showGithubCounts = true },
        ),
    )
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 760.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
        ) {
            item("intro") {
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Brand()
                    VexSectionLabel("Visão geral", "Acompanhe o que está acontecendo e abra a área correspondente.")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { go(Destination.SEARCH) }) {
                            Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Buscar")
                        }
                        TextButton(onClick = { go(Destination.CUSTOMIZE) }) { Text("Organizar painel") }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            val visibleRows = layout.order.filter(layout::isVisible)
            if (visibleRows.isNotEmpty()) {
                item("overview") { VexSectionLabel("Resumo dos módulos", modifier = Modifier.padding(bottom = 6.dp)) }
            }
            items(visibleRows, key = { it.id }) { id ->
                val entry = rows.getValue(id)
                ListItem(
                    headlineContent = { Text(entry.title, style = MaterialTheme.typography.titleMedium) },
                    supportingContent = {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(entry.summary, color = MaterialTheme.colorScheme.onSurface)
                            Text(entry.details, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    leadingContent = { Icon(entry.icon, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = {
                        if (entry.action != null) TextButton(onClick = entry.action) { Text("Consultar") }
                        else Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                    },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp).clickable { go(entry.destination) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (visibleRows.isEmpty()) item("empty") {
                VexEmptyState("Nenhum resumo visível", "Você pode reativar módulos em Organizar painel.")
            }
            if (shortcuts.visible.isNotEmpty()) item("shortcuts") {
                Spacer(Modifier.height(24.dp))
                VexSectionLabel("Atalhos escolhidos")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    shortcuts.visible.forEach { shortcut ->
                        val target = shortcut.target()
                        OutlinedButton(onClick = { go(target) }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(target.icon, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(target.label)
                        }
                    }
                }
            }
        }
    }
    if (showGithubCounts) GithubDashboardCountsDialog(githubCounts) { showGithubCounts = false }
}

@Composable
private fun DashboardPersonalization(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { DashboardLayoutPreferences(context) }
    var layout by remember(prefs) { mutableStateOf(prefs.read()) }
    var shortcuts by remember(prefs) { mutableStateOf(prefs.readShortcuts()) }
    fun update(next: DashboardLayout) { layout = next; prefs.save(next) }
    fun update(next: DashboardShortcuts) { shortcuts = next; prefs.saveShortcuts(next) }
    val names = mapOf(DashboardCard.DOWNLOADS to "Downloads", DashboardCard.PROJECTS to "Projetos",
        DashboardCard.ACTIVITY to "Atividades", DashboardCard.UPDATES to "Atualizações",
        DashboardCard.GITHUB_COUNTS to "GitHub")
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { VexScreenHeader("Organizar painel", "As alterações são salvas neste aparelho.", onBack) }
        item { VexSectionLabel("Ordem e visibilidade", modifier = Modifier.padding(16.dp)) }
        items(layout.order, key = { it.id }) { card ->
            val index = layout.order.indexOf(card)
            ListItem(
                headlineContent = { Text(names.getValue(card)) },
                leadingContent = { Checkbox(layout.isVisible(card), { update(layout.toggle(card)) }) },
                trailingContent = {
                    Row {
                        IconButton(onClick = { update(layout.move(card, -1)) }, enabled = index > 0) {
                            Icon(Icons.Filled.ArrowUpward, "Mover ${names.getValue(card)} para cima")
                        }
                        IconButton(onClick = { update(layout.move(card, 1)) }, enabled = index < layout.order.lastIndex) {
                            Icon(Icons.Filled.ArrowDownward, "Mover ${names.getValue(card)} para baixo")
                        }
                    }
                },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
            )
        }
        item { HorizontalDivider(); VexSectionLabel("Atalhos", modifier = Modifier.padding(16.dp)) }
        items(DashboardShortcut.entries, key = { it.id }) { shortcut ->
            ListItem(
                headlineContent = { Text(shortcut.target().label) },
                leadingContent = { Checkbox(shortcut in shortcuts.visible, { update(shortcuts.toggle(shortcut)) }) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
            )
        }
        item {
            TextButton(modifier = Modifier.padding(16.dp), onClick = {
                update(DashboardLayout.decode("", ""))
                update(DashboardShortcuts.decode(null))
            }) { Text("Restaurar padrão") }
        }
    }
}

@Composable
private fun Brand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Image(painterResource(R.drawable.ic_reivex_launcher), contentDescription = null, modifier = Modifier.size(44.dp))
        Text("ReiVex", style = MaterialTheme.typography.headlineMedium)
    }
}
