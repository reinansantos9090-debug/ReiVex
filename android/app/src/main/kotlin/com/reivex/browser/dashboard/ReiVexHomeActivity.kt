package com.reivex.browser.dashboard

import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.reivex.browser.downloads.DownloadBrowserActivity
import com.reivex.browser.activity.ActivityScreen
import com.reivex.browser.settings.PlatformSettingsScreen
import com.reivex.browser.downloads.DownloadsActivity
import com.reivex.browser.downloads.DownloadsScreen
import com.reivex.browser.downloads.CompletedFilesScreen
import com.reivex.browser.downloads.SmartDownloadClipboard
import com.reivex.browser.downloads.SmartDownloadSuggestion
import com.reivex.browser.downloads.SmartDownloadNotifications
import com.reivex.browser.downloads.DownloadBatchScreen
import com.reivex.browser.downloads.DownloadIntegrityScreen
import com.reivex.browser.downloads.DownloadLinkCheckScreen
import com.reivex.browser.portability.BrowserFavoritesBackupScreen
import com.reivex.browser.downloads.ScheduledDownloadsScreen
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import com.reivex.browser.ui.motion.startReiVexPane
import com.reivex.browser.ui.components.ReiVexPageTransition
import com.reivex.browser.ui.components.VexScreenHeader

class ReiVexHomeActivity : ComponentActivity() {
    private val smartClipboard by lazy { SmartDownloadClipboard(applicationContext) }
    private var copiedDownload by mutableStateOf<String?>(null)
    private var clipboardShortcut by mutableIntStateOf(0)

    private var listeningForCopy = false
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener { updateCopiedDownload() }

    private fun stopClipboardObserver() {
        if (listeningForCopy) smartClipboard.removeListener(clipboardListener)
        listeningForCopy = false
    }

    private fun updateCopiedDownload() {
        copiedDownload = smartClipboard.suggestion(hasFocus = hasWindowFocus())
        copiedDownload?.let { SmartDownloadNotifications.offer(this, it) }
    }

    private fun smartDownloadSettingsChanged() {
        SmartDownloadNotifications.sync(this)
        stopClipboardObserver()
        if (hasWindowFocus() && smartClipboard.isEnabled()) {
            smartClipboard.addListener(clipboardListener)
            listeningForCopy = true
        }
        updateCopiedDownload()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            if (!listeningForCopy && smartClipboard.isEnabled()) {
                smartClipboard.addListener(clipboardListener)
                listeningForCopy = true
            }
            updateCopiedDownload()
        } else {
            stopClipboardObserver()
            copiedDownload = null
        }
    }

    override fun onDestroy() {
        stopClipboardObserver()
        super.onDestroy()
    }

    private fun handleCopiedDownload(openEditor: Boolean) {
        val url = copiedDownload ?: return
        smartClipboard.handled(url)
        SmartDownloadNotifications.clearOffer(this)
        copiedDownload = null
        if (openEditor) {
            startReiVexPane(this, Intent(this, DownloadsActivity::class.java).putExtra("downloadUrl", url))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == SmartDownloadNotifications.ACTION_CHECK_CLIPBOARD) {
            clipboardShortcut++
            updateCopiedDownload()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action == SmartDownloadNotifications.ACTION_CHECK_CLIPBOARD) clipboardShortcut++
        SmartDownloadNotifications.sync(this)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            ReiVexComposeTheme {
                ReiVexShell(
                    copiedDownload = copiedDownload,
                    clipboardShortcut = clipboardShortcut,
                    reviewCopiedDownload = { handleCopiedDownload(openEditor = true) },
                    ignoreCopiedDownload = { handleCopiedDownload(openEditor = false) },
                    onSmartDownloadChange = ::smartDownloadSettingsChanged,
                    openBrowser = { startReiVexPane(this, Intent(this, DownloadBrowserActivity::class.java)) },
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

internal fun visibleDownloadRoute(route: Destination): Destination = when {
    route == Destination.TRANSFER -> Destination.DOWNLOADS
    route in retiredRoutes -> Destination.HOME
    else -> route
}

internal fun selectedPrimaryRoute(route: Destination): Destination? = when (visibleDownloadRoute(route)) {
    // The overview is not the Downloads tab. Keeping the tab unselected here
    // exposes its actual open action to accessibility services.
    Destination.HOME -> null
    Destination.DOWNLOADS -> Destination.DOWNLOADS
    Destination.BROWSER, Destination.FILES, Destination.SCHEDULED -> route
    else -> Destination.MORE
}

internal fun shellParentRoute(route: Destination, toolParent: Destination? = null): Destination =
    when (visibleDownloadRoute(route)) {
        Destination.BACKUP -> Destination.SETTINGS
        Destination.ACTIVITY, Destination.BATCH, Destination.INTEGRITY,
        Destination.LINK_CHECK, Destination.SETTINGS -> toolParent?.let(::visibleDownloadRoute) ?: Destination.MORE
        else -> Destination.HOME
    }

internal val primaryRoutes = listOf(Destination.DOWNLOADS, Destination.BROWSER, Destination.SCHEDULED,
    Destination.FILES, Destination.MORE)

private fun Destination.navigationIcon(selected: Boolean): ImageVector = if (selected) icon else when (this) {
    Destination.DOWNLOADS -> Icons.Outlined.Download
    Destination.BROWSER -> Icons.Outlined.Language
    Destination.SCHEDULED -> Icons.Outlined.Schedule
    Destination.FILES -> Icons.Outlined.FolderOpen
    Destination.MORE -> Icons.Outlined.MoreHoriz
    else -> icon
}

@Composable
private fun ReiVexShell(
    openBrowser: () -> Unit,
    copiedDownload: String?,
    clipboardShortcut: Int,
    reviewCopiedDownload: () -> Unit,
    ignoreCopiedDownload: () -> Unit,
    onSmartDownloadChange: () -> Unit,
) {
    var savedDestination by rememberSaveable { mutableStateOf(Destination.HOME) }
    val destination = visibleDownloadRoute(savedDestination)
    var toolParent by rememberSaveable { mutableStateOf<Destination?>(null) }
    val holder = rememberSaveableStateHolder()
    LaunchedEffect(clipboardShortcut) {
        if (clipboardShortcut != 0) {
            savedDestination = Destination.HOME
            toolParent = null
        }
    }

    fun route(requested: Destination) {
        val next = visibleDownloadRoute(requested)
        if (destination == next) return
        when (next) {
            Destination.BROWSER -> openBrowser()
            else -> {
                toolParent = if (next in setOf(Destination.ACTIVITY, Destination.BATCH,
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
                ReiVexPageTransition(destination, label = "ReiVex page", modifier = modifier) { page ->
                    holder.SaveableStateProvider(page.name) {
                        when (page) {
                            Destination.HOME -> Column(Modifier.fillMaxSize()) {
                                copiedDownload?.let { url ->
                                    SmartDownloadSuggestion(url, reviewCopiedDownload, ignoreCopiedDownload)
                                }
                                Box(Modifier.weight(1f)) { DownloadFocusHub(go = ::route) }
                            }
                            Destination.MORE -> ToolDirectory(onBack = ::goBack, go = ::route)
                            Destination.DOWNLOADS -> DownloadsScreen(showBrowserShortcut = false)
                            Destination.FILES -> CompletedFilesScreen()
                            Destination.SCHEDULED -> ScheduledDownloadsScreen()
                            Destination.BATCH -> DownloadBatchScreen(onBack = ::goBack)
                            Destination.INTEGRITY -> DownloadIntegrityScreen(onBack = ::goBack)
                            Destination.LINK_CHECK -> DownloadLinkCheckScreen(onBack = ::goBack)
                            Destination.ACTIVITY -> ActivityScreen(onBack = ::goBack, downloadsOnly = true)
                            Destination.BACKUP -> BrowserFavoritesBackupScreen(onBack = ::goBack)
                            Destination.SETTINGS -> PlatformSettingsScreen(
                                onBack = ::goBack, onActivity = { route(Destination.ACTIVITY) },
                                onBackup = { route(Destination.BACKUP) },
                                onSmartDownloadChange = onSmartDownloadChange,
                            )
                            else -> Unit // Browser retains its separate WebView lifecycle.
                        }
                    }
                }
            }
            if (rail) {
                Row(Modifier.fillMaxSize()) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.background) {
                        primaryRoutes.forEach { entry ->
                            NavigationRailItem(
                                selected = active == entry, onClick = { route(entry) },
                                icon = { Icon(entry.navigationIcon(active == entry), contentDescription = null) },
                                label = { Text(entry.label) },
                                colors = NavigationRailItemDefaults.colors(
                                    indicatorColor = MaterialTheme.colorScheme.background,
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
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
                        ClassicReiVexNavigation(active, labels, ::route)
                    }
                }
            }
        }
    }
}

@Composable
private fun ClassicReiVexNavigation(
    selected: Destination?, showLabels: Boolean, onClick: (Destination) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        primaryRoutes.forEach { route ->
            val active = route == selected
            val tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                Modifier.weight(1f).heightIn(min = 64.dp)
                    .selectable(selected = active, onClick = { onClick(route) }, role = Role.Tab)
                    .padding(horizontal = 2.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(route.navigationIcon(active), if (showLabels) null else route.label,
                    tint = tint, modifier = Modifier.size(24.dp))
                if (showLabels) {
                    Spacer(Modifier.height(4.dp))
                    Text(route.label, style = MaterialTheme.typography.labelMedium, color = tint,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ToolDirectory(onBack: () -> Unit, go: (Destination) -> Unit) = Directory(
    title = "Mais",
    subtitle = null,
    tools = listOf(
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
    title: String, subtitle: String?, tools: List<Pair<Destination, String>>,
    onBack: () -> Unit, go: (Destination) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { VexScreenHeader(title, subtitle, onBack = onBack) }
        items(tools, key = { it.first.name }) { (entry, description) ->
            ListItem(
                headlineContent = { Text(entry.label, style = MaterialTheme.typography.titleMedium) },
                supportingContent = { Text(description, style = MaterialTheme.typography.bodyMedium) },
                leadingContent = { Icon(entry.icon, null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable { go(entry) },
            )
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}
