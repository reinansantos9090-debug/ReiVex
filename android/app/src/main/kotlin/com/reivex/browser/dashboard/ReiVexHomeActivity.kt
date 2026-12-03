package com.reivex.browser.dashboard

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.History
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reivex.browser.downloads.DownloadBrowserActivity
import com.reivex.browser.activity.ActivityScreen
import com.reivex.browser.settings.PlatformSettingsScreen
import com.reivex.browser.downloads.DownloadsActivity
import com.reivex.browser.downloads.DownloadBatchScreen
import com.reivex.browser.downloads.DownloadIntegrityScreen
import com.reivex.browser.downloads.DownloadLinkCheckScreen
import com.reivex.browser.portability.BrowserFavoritesBackupScreen
import com.reivex.browser.downloads.TransferCenterScreen
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import com.reivex.browser.ui.components.VexScreenHeader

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
    TRANSFER("Fila", Icons.Filled.Speed),
    SCHEDULED("Agendados", Icons.Filled.Schedule),
    BATCH("Importar links", Icons.Filled.PlaylistAdd),
    INTEGRITY("Integridade", Icons.Filled.Verified),
    LINK_CHECK("Checar link", Icons.Filled.Link),
    ACTIVITY("Atividades", Icons.Filled.History),
    SETTINGS("Configurações", Icons.Filled.Settings),
    BACKUP("Backup de favoritos", Icons.Filled.Backup),
    MORE("Mais", Icons.Filled.MoreHoriz),

    // Retain serialized enum names so Android can restore a process saved before
    // this product change. No retired workspace screen is composed or linked.
    LEGACY("", Icons.Filled.Dashboard),
    LEGACY_DASHBOARD("", Icons.Filled.Dashboard),
    LEGACY_ACTIVITY("", Icons.Filled.History),
    PROJECTS("", Icons.Filled.Dashboard),
    GITHUB("", Icons.Filled.Dashboard),
    UPDATES("", Icons.Filled.History),
    SEARCH("", Icons.Filled.Search),
    CUSTOMIZE("", Icons.Filled.Settings),
}

private val retiredRoutes = setOf(Destination.LEGACY, Destination.LEGACY_DASHBOARD,
    Destination.LEGACY_ACTIVITY, Destination.PROJECTS, Destination.GITHUB, Destination.UPDATES,
    Destination.SEARCH, Destination.CUSTOMIZE)

internal fun visibleDownloadRoute(route: Destination): Destination =
    if (route in retiredRoutes) Destination.HOME else route

internal fun selectedPrimaryRoute(route: Destination): Destination? = when (visibleDownloadRoute(route)) {
    // The overview is not the Downloads tab. Keeping the tab unselected here
    // exposes its actual open action to accessibility services.
    Destination.HOME -> null
    Destination.DOWNLOADS -> Destination.DOWNLOADS
    Destination.BROWSER, Destination.FILES, Destination.TRANSFER -> route
    else -> Destination.MORE
}

internal fun shellParentRoute(route: Destination, toolParent: Destination? = null): Destination =
    when (visibleDownloadRoute(route)) {
        Destination.BACKUP -> Destination.SETTINGS
        Destination.ACTIVITY, Destination.TRANSFER, Destination.SCHEDULED, Destination.BATCH, Destination.INTEGRITY,
        Destination.LINK_CHECK, Destination.SETTINGS -> toolParent?.let(::visibleDownloadRoute) ?: Destination.MORE
        else -> Destination.HOME
    }

private val primaryRoutes = listOf(Destination.DOWNLOADS, Destination.BROWSER, Destination.TRANSFER,
    Destination.FILES, Destination.MORE)

@Composable
private fun ReiVexShell(openDownloads: () -> Unit, openBrowser: () -> Unit, openFiles: () -> Unit) {
    var savedDestination by rememberSaveable { mutableStateOf(Destination.HOME) }
    val destination = visibleDownloadRoute(savedDestination)
    var toolParent by rememberSaveable { mutableStateOf<Destination?>(null) }
    val holder = rememberSaveableStateHolder()

    fun route(requested: Destination) {
        val next = visibleDownloadRoute(requested)
        if (destination == next) return
        when (next) {
            Destination.DOWNLOADS -> openDownloads()
            Destination.BROWSER -> openBrowser()
            Destination.FILES -> openFiles()
            else -> {
                toolParent = if (next in setOf(Destination.TRANSFER, Destination.SCHEDULED, Destination.ACTIVITY, Destination.BATCH,
                        Destination.INTEGRITY, Destination.LINK_CHECK, Destination.SETTINGS)) destination else null
                savedDestination = next
            }
        }
    }
    fun goBack() { savedDestination = shellParentRoute(destination, toolParent) }
    BackHandler(enabled = destination != Destination.HOME, onBack = ::goBack)

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val rail = maxWidth >= 720.dp
            val labels = maxWidth >= 360.dp && androidx.compose.ui.platform.LocalDensity.current.fontScale < 1.3f
            val active = selectedPrimaryRoute(destination)
            val body: @Composable (Modifier) -> Unit = { modifier ->
                AnimatedContent(
                    targetState = destination, modifier = modifier,
                    // Keep each page opaque to avoid blending text during the transition.
                    transitionSpec = {
                        val forward = if (targetState == shellParentRoute(initialState, toolParent)) -1 else 1
                        slideInHorizontally(tween(160)) { it / 26 * forward }
                            .togetherWith(slideOutHorizontally(tween(160)) { -it / 26 * forward })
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
                                Destination.SCHEDULED -> TransferCenterScreen(onBack = ::goBack, scheduledOnly = true)
                                Destination.BATCH -> DownloadBatchScreen(onBack = ::goBack)
                                Destination.INTEGRITY -> DownloadIntegrityScreen(onBack = ::goBack)
                                Destination.LINK_CHECK -> DownloadLinkCheckScreen(onBack = ::goBack)
                                Destination.ACTIVITY -> ActivityScreen(onBack = ::goBack, downloadsOnly = true)
                                Destination.BACKUP -> BrowserFavoritesBackupScreen(onBack = ::goBack)
                                Destination.SETTINGS -> PlatformSettingsScreen(
                                    onBack = ::goBack, onActivity = { route(Destination.ACTIVITY) },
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
                    // Keep editors/scanners focused, especially while the keyboard is open.
                    if (destination !in setOf(Destination.BACKUP, Destination.BATCH, Destination.INTEGRITY, Destination.LINK_CHECK)) {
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
    subtitle = "Cada tarefa abre em sua própria tela",
    tools = listOf(
        Destination.SCHEDULED to "Consulte os próximos downloads agendados",
        Destination.BATCH to "Adicione vários links de uma vez, por texto ou arquivo",
        Destination.INTEGRITY to "Calcule o SHA-256 de um arquivo e compare com a fonte",
        Destination.LINK_CHECK to "Confira a resposta, tamanho e suporte a retomada",
        Destination.ACTIVITY to "Consulte o histórico de downloads e navegação",
        Destination.SETTINGS to "Conexões, rede, armazenamento e privacidade",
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
