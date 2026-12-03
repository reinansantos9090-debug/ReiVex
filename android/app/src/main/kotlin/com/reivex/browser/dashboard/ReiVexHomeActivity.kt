package com.reivex.browser.dashboard

import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.reivex.browser.projects.ProjectsScreen
import com.reivex.browser.projects.ProjectsStore
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ReiVexHomeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ReiVexComposeTheme {
                ReiVexShell(
                    openDownloads = { startActivity(Intent(this, DownloadsActivity::class.java)) },
                    openBrowser = { startActivity(Intent(this, DownloadBrowserActivity::class.java)) },
                )
            }
        }
    }
}

private enum class Destination(val label: String, val icon: ImageVector) {
    HOME("Início", Icons.Filled.Dashboard),
    DOWNLOADS("Downloads", Icons.Filled.Download),
    BROWSER("Navegador", Icons.Filled.Language),
    PROJECTS("Projetos", Icons.Filled.Folder),
    GITHUB("GitHub", Icons.Filled.Code),
    ACTIVITY("Atividades", Icons.Filled.History),
    UPDATES("Atualizações", Icons.Filled.SystemUpdate),
    SETTINGS("Configurações", Icons.Filled.Settings),
    SEARCH("Busca global", Icons.Filled.Search),
    BACKUP("Backup", Icons.Filled.Backup),
}

@Composable
private fun ReiVexShell(openDownloads: () -> Unit, openBrowser: () -> Unit) {
    var destination by rememberSaveable { mutableStateOf(Destination.HOME) }
    var more by rememberSaveable { mutableStateOf(false) }
    var projectTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var entryTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var githubTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val backup = remember(context) { ProjectsPortableBackupSource(ProjectsStore.get(context)) }
    fun route(next: Destination) {
        more = false
        when (next) {
            Destination.DOWNLOADS -> openDownloads()
            Destination.BROWSER -> openBrowser()
            else -> {
                if (next == Destination.PROJECTS) { projectTarget = null; entryTarget = null }
                if (next == Destination.GITHUB) githubTarget = null
                destination = next
            }
        }
    }
    BackHandler(enabled = destination != Destination.HOME || more) {
        when {
            more -> more = false
            destination == Destination.GITHUB && githubTarget != null -> {
                githubTarget = null
                destination = Destination.PROJECTS
            }
            else -> destination = Destination.HOME
        }
    }
    Surface(modifier = Modifier.fillMaxSize(), color = Color(0xFF080B12)) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val hasRail = maxWidth >= 720.dp
            val hasInspector = maxWidth >= 1040.dp
            val body: @Composable (Modifier) -> Unit = { modifier ->
                Box(modifier) {
                    when (destination) {
                        Destination.HOME -> Dashboard(
                            showInspector = hasInspector, go = ::route,
                        )
                        Destination.PROJECTS -> ProjectsScreen(
                            onBack = { route(Destination.HOME) }, initialProjectId = projectTarget, initialEntryId = entryTarget,
                            onGitHub = { projectId, repository ->
                                projectTarget = projectId; entryTarget = null
                                githubTarget = repository; destination = Destination.GITHUB
                            },
                        )
                        Destination.GITHUB -> GithubScreen(
                            onBack = {
                                if (githubTarget != null) { githubTarget = null; destination = Destination.PROJECTS }
                                else route(Destination.HOME)
                            }, projectRepository = githubTarget,
                        )
                        Destination.ACTIVITY -> ActivityScreen(onBack = { route(Destination.HOME) })
                        Destination.UPDATES -> UpdatesScreen(onBack = { route(Destination.HOME) })
                        Destination.SEARCH -> ReiVexGlobalSearch(
                            onBack = { route(Destination.HOME) },
                            onProject = { projectId, entryId ->
                                projectTarget = projectId; entryTarget = entryId; destination = Destination.PROJECTS
                            },
                            onGitHub = { route(Destination.GITHUB) },
                        )
                        Destination.BACKUP -> BackupScreen(backup, onBack = { route(Destination.SETTINGS) })
                        Destination.SETTINGS -> PlatformSettingsScreen(
                            onBack = { route(Destination.HOME) },
                            onGitHub = { route(Destination.GITHUB) },
                            onUpdates = { route(Destination.UPDATES) },
                            onActivity = { route(Destination.ACTIVITY) },
                            onBackup = { route(Destination.BACKUP) },
                        )
                        else -> Unit // Activities are opened directly; never stored as shell routes.
                    }
                }
            }
            if (hasRail) {
                Row(Modifier.fillMaxSize()) {
                    Surface(color = Color(0xFF0D111B), modifier = Modifier.width(184.dp).fillMaxHeight()) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                            Brand()
                            Spacer(Modifier.height(14.dp))
                            Destination.entries.forEach { entry ->
                                val selected = entry == destination
                                Surface(
                                    onClick = { route(entry) },
                                    color = if (selected) Color(0xFF33235D) else Color.Transparent,
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                ) {
                                    Row(
                                        Modifier.heightIn(min = 50.dp).padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    ) {
                                        Icon(entry.icon, contentDescription = null, modifier = Modifier.size(19.dp))
                                        Text(entry.label, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                        }
                    }
                    VerticalDivider(color = Color(0xFF232738))
                    body(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    body(Modifier.weight(1f).fillMaxWidth())
                    NavigationBar(containerColor = Color(0xFF0D111B)) {
                        listOf(Destination.HOME, Destination.DOWNLOADS, Destination.BROWSER, Destination.PROJECTS).forEach { entry ->
                            NavigationBarItem(
                                selected = destination == entry,
                                onClick = { route(entry) },
                                icon = { Icon(entry.icon, contentDescription = entry.label) },
                                label = { Text(entry.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                        NavigationBarItem(
                            selected = more || destination == Destination.SETTINGS,
                            onClick = { more = true },
                            icon = { Icon(Icons.Filled.MoreHoriz, contentDescription = "Mais") },
                            label = { Text("Mais") },
                        )
                    }
                }
            }
        }
    }
    if (more) MoreDestinations(onDismiss = { more = false }, go = ::route)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoreDestinations(onDismiss: () -> Unit, go: (Destination) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        ListItem(headlineContent = { Text("Mais ferramentas") })
        listOf(Destination.GITHUB, Destination.ACTIVITY, Destination.UPDATES, Destination.SEARCH,
            Destination.BACKUP, Destination.SETTINGS).forEach { entry ->
            TextButton(
                onClick = { go(entry) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            ) {
                Icon(entry.icon, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(entry.label)
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

private data class CardData(
    val card: DashboardCard,
    val title: String,
    val summary: String,
    val details: String,
    val icon: ImageVector,
    val destination: Destination,
    val actionLabel: String = "Abrir",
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
private fun Dashboard(showInspector: Boolean, go: (Destination) -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { DashboardLayoutPreferences(context) }
    var layout by remember(prefs) { mutableStateOf(prefs.read()) }
    fun update(next: DashboardLayout) {
        layout = next
        prefs.save(next)
    }
    val shortcutsPrefs = remember(context) { context.getSharedPreferences("reivex_dashboard_shortcuts", 0) }
    var shortcuts by remember(shortcutsPrefs) {
        mutableStateOf(DashboardShortcuts.decode(shortcutsPrefs.getString("visible", null)))
    }
    fun updateShortcuts(next: DashboardShortcuts) {
        shortcuts = next
        shortcutsPrefs.edit().putString("visible", next.encode()).apply()
    }
    var selected by rememberSaveable { mutableStateOf<DashboardCard?>(null) }
    var editing by rememberSaveable { mutableStateOf(false) }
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
            actionLabel = "Consultar", action = { showGithubCounts = true },
        ),
    )
    val picked = selected?.takeIf(layout::isVisible)?.let(rows::get)
    fun select(data: CardData) { selected = data.card }
    Row(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            contentPadding = PaddingValues(17.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item("brand") { Brand() }
            item("title") {
                Column {
                    Text("Visão geral", style = MaterialTheme.typography.headlineMedium)
                    Text("Organize seus downloads, navegação e projetos.", color = Color(0xFFA9AEC1))
                }
            }
            item("controls") {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { editing = true }) { Text("Personalizar painel") }
                    OutlinedButton(onClick = { go(Destination.SEARCH) }) { Text("Buscar") }
                }
            }
            if (shortcuts.visible.isNotEmpty()) item("shortcuts") {
                Column {
                    Text("Atalhos", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        shortcuts.visible.forEach { shortcut ->
                            val target = shortcut.target()
                            AssistChip(onClick = { go(target) }, label = { Text(target.label) },
                                leadingIcon = { Icon(target.icon, contentDescription = null, modifier = Modifier.size(16.dp)) })
                        }
                    }
                }
            }
            items(layout.order.filter(layout::isVisible), key = { it.id }) { id ->
                val data = rows.getValue(id)
                val isSelected = selected == id
                Card(
                    onClick = { select(data) },
                    shape = MaterialTheme.shapes.medium,
                    border = BorderStroke(1.dp, if (isSelected) Color(0xFF9C78F0) else Color(0xFF242839)),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF121725)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(shape = MaterialTheme.shapes.small, color = Color(0xFF352259)) {
                            Icon(data.icon, contentDescription = null,
                                tint = Color(0xFFE0D2FF), modifier = Modifier.padding(9.dp).size(21.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(data.title, style = MaterialTheme.typography.titleMedium)
                            Text(data.summary, color = Color(0xFFDDD9EB))
                            if (id == DashboardCard.GITHUB_COUNTS) {
                                Text(data.details, style = MaterialTheme.typography.bodySmall, color = Color(0xFFA9AEC1))
                            }
                        }
                        TextButton(onClick = { data.action?.invoke() ?: go(data.destination) }) { Text(data.actionLabel) }
                    }
                }
            }
            if (layout.order.none(layout::isVisible)) {
                item("empty") { Text("Todos os cartões estão ocultos. Você pode reexibi-los em Personalizar painel.") }
            }
            if (!showInspector && picked != null) {
                item("details") {
                    DashboardDetail(picked, Modifier.fillMaxWidth(), go)
                }
            }
        }
        if (showInspector) {
            VerticalDivider(color = Color(0xFF242839))
            DashboardDetail(picked, Modifier.width(285.dp).fillMaxHeight(), go)
        }
    }
    if (showGithubCounts) GithubDashboardCountsDialog(githubCounts) { showGithubCounts = false }
    if (editing) {
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("Personalizar painel") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    layout.order.forEachIndexed { index, card ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = layout.isVisible(card), onCheckedChange = { update(layout.toggle(card)) })
                            Text(rows.getValue(card).title, Modifier.weight(1f))
                            IconButton(onClick = { update(layout.move(card, -1)) }, enabled = index > 0) {
                                Icon(Icons.Filled.ArrowUpward, contentDescription = "Mover para cima")
                            }
                            IconButton(onClick = { update(layout.move(card, 1)) }, enabled = index < layout.order.lastIndex) {
                                Icon(Icons.Filled.ArrowDownward, contentDescription = "Mover para baixo")
                            }
                        }
                    }
                    HorizontalDivider()
                    Text("Atalhos", style = MaterialTheme.typography.titleSmall)
                    DashboardShortcut.entries.forEach { shortcut ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = shortcut in shortcuts.visible,
                                onCheckedChange = { updateShortcuts(shortcuts.toggle(shortcut)) })
                            Text(shortcut.target().label)
                        }
                    }
                    TextButton(onClick = {
                        update(DashboardLayout.decode("", ""))
                        updateShortcuts(DashboardShortcuts.decode(null))
                    }) { Text("Restaurar padrão") }
                }
            },
            confirmButton = { TextButton(onClick = { editing = false }) { Text("Concluir") } },
        )
    }
}

@Composable
private fun DashboardDetail(item: CardData?, modifier: Modifier, go: (Destination) -> Unit) {
    Surface(modifier = modifier, color = Color(0xFF0E131E), shape = MaterialTheme.shapes.small) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(item?.title ?: "Detalhes", style = MaterialTheme.typography.titleLarge)
            if (item == null) Text("Selecione um cartão para ver os dados do módulo.", color = Color(0xFFA9AEC1))
            else {
                Text(item.summary)
                Text(item.details, color = Color(0xFFA9AEC1))
                HorizontalDivider(color = Color(0xFF242839))
                TextButton(onClick = { item.action?.invoke() ?: go(item.destination) }) {
                    Text(if (item.action != null) item.actionLabel else "Abrir ${item.title}")
                }
            }
        }
    }
}

@Composable
private fun Brand() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Image(painterResource(R.drawable.ic_reivex_launcher), contentDescription = null, modifier = Modifier.size(30.dp))
        Text("ReiVex", style = MaterialTheme.typography.titleLarge)
    }
}
