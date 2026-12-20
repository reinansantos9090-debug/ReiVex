package com.reivex.browser.dashboard

import com.reivex.browser.ui.components.VexTonalPanel
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import android.view.HapticFeedbackConstants
import com.reivex.browser.downloads.CopiedLinkAction
import com.reivex.browser.downloads.copiedLinkAction
import com.reivex.browser.downloads.smartBrowserIntent
import com.reivex.browser.downloads.smartEditorIntent
import com.reivex.browser.downloads.queueCopiedFile
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PublishedWithChanges
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.DevicesOther
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reivex.browser.downloads.DownloadBrowserActivity
import com.reivex.browser.activity.ActivityScreen
import com.reivex.browser.archives.RemoteZipPreviewScreen
import com.reivex.browser.nearby.LocalTransferScreen
import com.reivex.browser.filehub.peer.NearbyPeerScreen
import com.reivex.browser.settings.PlatformSettingsScreen
import com.reivex.browser.settings.ReiVexSettingsStyle
import com.reivex.browser.downloads.CompletedFilesScreen
import com.reivex.browser.medialibrary.video.RetiredVideoMetadataCleanup
import com.reivex.browser.medialibrary.video.LocalVideoPip
import com.reivex.browser.medialibrary.video.WithVideoPip
import com.reivex.browser.downloads.DownloadsScreen
import com.reivex.browser.downloads.SmartDownloadClipboard
import com.reivex.browser.downloads.SmartDownloadSuggestion
import com.reivex.browser.downloads.SmartDownloadNotifications
import com.reivex.browser.downloads.DownloadBatchScreen
import com.reivex.browser.downloads.DownloadIntegrityScreen
import com.reivex.browser.downloads.DownloadLinkCheckScreen
import com.reivex.browser.portability.BrowserFavoritesBackupScreen
import com.reivex.browser.downloads.TransferCenterScreen
import com.reivex.browser.ui.theme.ReiVexApplyLightSystemBars
import com.reivex.browser.ui.theme.LocalReiVexMainNavigationColors
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import com.reivex.browser.ui.theme.ReiVexTokens
import com.reivex.browser.ui.motion.startReiVexPane
import com.reivex.browser.ui.components.ReiVexPageTransition
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexNavigationRow
import com.reivex.browser.ui.components.VexSectionLabel

class ReiVexHomeActivity : ComponentActivity() {
    private val smartClipboard by lazy { SmartDownloadClipboard(applicationContext) }
    private val shellMessages = SnackbarHostState()
    private var copiedDownload by mutableStateOf<String?>(null)
    private var clipboardShortcut by mutableIntStateOf(0)
    private var copiedLinkAction by mutableStateOf(CopiedLinkAction.REVIEW)

    private var listeningForCopy = false
    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener { updateCopiedDownload() }

    private fun stopClipboardObserver() {
        if (listeningForCopy) smartClipboard.removeListener(clipboardListener)
        listeningForCopy = false
    }

    private fun updateCopiedDownload() {
        val link = smartClipboard.suggestion(hasFocus = hasWindowFocus())
        val newLink = link != null && copiedDownload != link
        copiedLinkAction = link?.let(::chooseCopiedLinkAction) ?: CopiedLinkAction.REVIEW
        copiedDownload = link
        if (link != null) {
            if (newLink && smartClipboard.vibrates()) {
                window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
            SmartDownloadNotifications.offer(this, link)
        }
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

    private fun chooseCopiedLinkAction(url: String): CopiedLinkAction =
        copiedLinkAction(url, smartClipboard.opensBrowser(), smartClipboard.skipsEditor())

    private fun handleCopiedDownload(openEditor: Boolean) {
        val url = copiedDownload ?: return
        smartClipboard.handled(url)
        SmartDownloadNotifications.clearOffer(this)
        copiedDownload = null
        if (!openEditor) return
        when (chooseCopiedLinkAction(url)) {
            CopiedLinkAction.BROWSER -> startReiVexPane(this, smartBrowserIntent(this, url))
            CopiedLinkAction.REVIEW -> startReiVexPane(this, smartEditorIntent(this, url))
            CopiedLinkAction.QUEUE -> lifecycleScope.launch {
                val added = try {
                    queueCopiedFile(this@ReiVexHomeActivity, url)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (!hasWindowFocus() || isFinishing) return@launch
                if (!added) startReiVexPane(this@ReiVexHomeActivity, smartEditorIntent(this@ReiVexHomeActivity, url))
                else if (!smartClipboard.silencesStatus()) {
                    shellMessages.showSnackbar("Link disponível em Downloads", duration = SnackbarDuration.Short)
                }
            }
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
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { RetiredVideoMetadataCleanup.run(applicationContext) }
        }
        if (intent.action == SmartDownloadNotifications.ACTION_CHECK_CLIPBOARD) clipboardShortcut++
        SmartDownloadNotifications.sync(this)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            ReiVexComposeTheme {
                ReiVexApplyLightSystemBars(window)
                WithVideoPip(this@ReiVexHomeActivity) {
                    ReiVexShell(
                        shellMessages = shellMessages,
                        copiedDownload = copiedDownload,
                        copiedLinkAction = copiedLinkAction,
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
}

internal enum class Destination(val label: String, val icon: ImageVector) {
    HOME("Início", Icons.Filled.Dashboard),
    DOWNLOADS("Downloads", Icons.Rounded.FileDownload),
    BROWSER("Navegador", Icons.Outlined.Language),
    FILES("Arquivos", Icons.Rounded.Folder),
    TRANSFER("Fila", Icons.Filled.Speed),
    SCHEDULED("Agendados", Icons.Rounded.EventAvailable),
    BATCH("Importar links", Icons.Rounded.PlaylistAdd),
    INTEGRITY("Integridade", Icons.Rounded.FactCheck),
    LINK_CHECK("Checar link", Icons.Rounded.Link),
    MEDIA_CONVERSION("Converter mídia", Icons.Rounded.PublishedWithChanges),
    MEDIA_INSPECTION("Informações da mídia", Icons.Rounded.Info),
    TEXT_EDITOR("Editor de texto", Icons.Rounded.EditNote),
    REMOTE_ZIP("Prévia de ZIP remoto", Icons.Rounded.FolderZip),
    WEBDAV_TOOL("WebDAV", Icons.Rounded.CloudQueue),
    SFTP_TOOL("SFTP", Icons.Rounded.Lock),
    FTPS_TOOL("FTPS", Icons.Rounded.EnhancedEncryption),
    ACTIVITY("Atividades", Icons.Rounded.History),
    DEVICES("Entre dispositivos", Icons.Rounded.Devices),
    DEVICE_PEER("Conectar a outro ReiVex", Icons.Rounded.DevicesOther),
    SETTINGS("Configurações", Icons.Rounded.Settings),
    BACKUP("Backup de favoritos", Icons.Rounded.BookmarkAdded),
    TOOLS("Ferramentas", Icons.Rounded.Build),
    MORE("", Icons.Filled.MoreHoriz), // saved name from the former tools tab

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
    route == Destination.MORE -> Destination.TOOLS
    route in retiredRoutes || route == Destination.HOME || route == Destination.TRANSFER -> Destination.DOWNLOADS
    else -> route
}

internal val primaryRoutes = listOf(
    Destination.DOWNLOADS, Destination.BROWSER, Destination.TOOLS, Destination.FILES, Destination.SETTINGS,
)

internal fun selectedPrimaryRoute(route: Destination, toolParent: Destination? = null): Destination? =
    when (val visible = visibleDownloadRoute(route)) {
        in primaryRoutes -> visible
        Destination.BACKUP -> Destination.SETTINGS
        else -> when (toolParent?.let(::visibleDownloadRoute)) {
            Destination.SETTINGS -> Destination.SETTINGS
            Destination.DOWNLOADS -> Destination.DOWNLOADS
            else -> Destination.TOOLS
        }
    }

internal fun shellParentRoute(route: Destination, toolParent: Destination? = null): Destination =
    when (visibleDownloadRoute(route)) {
        Destination.BACKUP -> Destination.SETTINGS
        Destination.DEVICE_PEER -> Destination.DEVICES
        Destination.ACTIVITY, Destination.SCHEDULED, Destination.BATCH, Destination.INTEGRITY,
        Destination.LINK_CHECK, Destination.MEDIA_CONVERSION, Destination.MEDIA_INSPECTION, Destination.TEXT_EDITOR, Destination.REMOTE_ZIP, Destination.WEBDAV_TOOL, Destination.SFTP_TOOL, Destination.FTPS_TOOL, Destination.DEVICES -> toolParent?.let(::visibleDownloadRoute) ?: Destination.TOOLS
        Destination.SETTINGS -> toolParent?.let(::visibleDownloadRoute)?.takeUnless { it == Destination.SETTINGS } ?: Destination.DOWNLOADS
        else -> Destination.DOWNLOADS
    }

@Composable
private fun ReiVexShell(
    shellMessages: SnackbarHostState,
    openBrowser: () -> Unit,
    copiedDownload: String?,
    copiedLinkAction: CopiedLinkAction,
    clipboardShortcut: Int,
    reviewCopiedDownload: () -> Unit,
    ignoreCopiedDownload: () -> Unit,
    onSmartDownloadChange: () -> Unit,
) {
    val videoPip = LocalVideoPip.current
    val videoPresentation = videoPip?.inPip == true || videoPip?.fullscreen == true
    var savedDestination by rememberSaveable { mutableStateOf(Destination.DOWNLOADS) }
    val destination = visibleDownloadRoute(savedDestination)
    var openQueueInDownloads by rememberSaveable {
        mutableStateOf(savedDestination == Destination.TRANSFER)
    }
    var toolParent by rememberSaveable { mutableStateOf<Destination?>(null) }
    var settingsParent by rememberSaveable { mutableStateOf<Destination?>(null) }
    val holder = rememberSaveableStateHolder()
    LaunchedEffect(Unit) {
        if (savedDestination == Destination.TRANSFER) savedDestination = Destination.DOWNLOADS
    }
    LaunchedEffect(clipboardShortcut) {
        if (clipboardShortcut != 0) {
            savedDestination = Destination.DOWNLOADS
            toolParent = null
            settingsParent = null
        }
    }

    fun route(requested: Destination) {
        if (requested == Destination.TRANSFER) {
            openQueueInDownloads = true
            savedDestination = Destination.DOWNLOADS
            toolParent = null
            return
        }
        val next = visibleDownloadRoute(requested)
        if (destination == next) return
        when (next) {
            Destination.BROWSER -> openBrowser()
            else -> {
                if (next == Destination.SETTINGS) settingsParent = destination
                if (next != Destination.DEVICE_PEER) {
                    toolParent = if (next in setOf(Destination.SCHEDULED, Destination.ACTIVITY, Destination.BATCH,
                            Destination.INTEGRITY, Destination.LINK_CHECK, Destination.MEDIA_CONVERSION, Destination.MEDIA_INSPECTION, Destination.TEXT_EDITOR, Destination.REMOTE_ZIP, Destination.WEBDAV_TOOL, Destination.SFTP_TOOL, Destination.FTPS_TOOL, Destination.DEVICES)) destination else null
                }
                savedDestination = next
            }
        }
    }
    fun goBack() { savedDestination = shellParentRoute(destination, if (destination == Destination.SETTINGS) settingsParent else toolParent) }
    BackHandler(enabled = destination != Destination.DOWNLOADS, onBack = ::goBack)

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val rail = maxWidth >= 720.dp
            val labels = maxWidth >= 360.dp && androidx.compose.ui.platform.LocalDensity.current.fontScale < 1.3f
            val active = selectedPrimaryRoute(destination, toolParent)
            val body: @Composable (Modifier) -> Unit = { modifier ->
                Box(modifier) {
                    ReiVexPageTransition(destination, modifier = Modifier.fillMaxSize()) { page ->
                        holder.SaveableStateProvider(page.name) {
                            when (page) {
                                Destination.DOWNLOADS -> Column(Modifier.fillMaxSize().imePadding()) {
                                    copiedDownload?.let { url ->
                                        SmartDownloadSuggestion(url, when (copiedLinkAction) {
                                            CopiedLinkAction.BROWSER -> "Abrir no navegador"
                                            CopiedLinkAction.QUEUE -> "Adicionar a Downloads"
                                            CopiedLinkAction.REVIEW -> "Revisar download"
                                        }, reviewCopiedDownload, ignoreCopiedDownload)
                                    }
                                    Box(Modifier.weight(1f).fillMaxWidth()) {
                                        DownloadsScreen(
                                            isActive = page == destination,
                                            workspaceRequest = if (openQueueInDownloads) 1 else 0,
                                            onWorkspaceRequestConsumed = { openQueueInDownloads = false },
                                            onImportLinks = { route(Destination.BATCH) },
                                            onOpenSettings = { route(Destination.SETTINGS) },
                                        )
                                    }
                                }
                                Destination.FILES -> Box(Modifier.fillMaxSize().imePadding()) {
                                    CompletedFilesScreen(isActive = page == destination)
                                }
                                Destination.TOOLS -> ToolDirectory(onBack = ::goBack, go = ::route)
                                Destination.SCHEDULED -> TransferCenterScreen(onBack = ::goBack, scheduledOnly = true)
                                Destination.BATCH -> DownloadBatchScreen(onBack = ::goBack)
                                Destination.INTEGRITY -> DownloadIntegrityScreen(onBack = ::goBack)
                                Destination.LINK_CHECK -> DownloadLinkCheckScreen(onBack = ::goBack)
                                Destination.MEDIA_CONVERSION -> if (page == destination) {
                                    com.reivex.browser.medialibrary.conversion.MediaConversionScreen(onBack = ::goBack)
                                }
                                Destination.MEDIA_INSPECTION -> if (page == destination) {
                                    com.reivex.browser.medialibrary.inspection.MediaInspectionScreen(onBack = ::goBack)
                                }
                                Destination.TEXT_EDITOR -> if (page == destination) {
                                    com.reivex.browser.editor.PlainTextEditorScreen(onBack = ::goBack)
                                }
                                Destination.REMOTE_ZIP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    RemoteZipPreviewScreen(isActive = page == destination, onBack = ::goBack)
                                } else Column(
                                    Modifier.fillMaxSize().padding(24.dp),
                                    verticalArrangement = Arrangement.Center,
                                ) {
                                    Text("Prévia de ZIP remoto indisponível", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "Este recurso precisa do Android 8 ou mais novo. " +
                                            "Neste aparelho, baixe o arquivo ZIP para abrir o conteúdo.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
                                    )
                                    TextButton(onClick = ::goBack) { Text("Voltar") }
                                }
                                Destination.FTPS_TOOL -> if (page == destination) {
                                    com.reivex.browser.filehub.ftps.FtpsBrowserScreen(onBack = ::goBack)
                                }
                                Destination.SFTP_TOOL -> if (page == destination) {
                                    com.reivex.browser.filehub.sftp.SftpBrowserScreen(onBack = ::goBack)
                                }
                                Destination.WEBDAV_TOOL -> if (page == destination) {
                                    com.reivex.browser.filehub.webdav.WebDavBrowserScreen(onBack = ::goBack)
                                }
                                Destination.DEVICES -> if (page == destination) {
                                    // The route owns the local session only while displayed.
                                    LocalTransferScreen(onBack = ::goBack, onConnectToPeer = { route(Destination.DEVICE_PEER) })
                                }
                                Destination.DEVICE_PEER -> if (page == destination) {
                                    NearbyPeerScreen(onBack = ::goBack)
                                }
                                Destination.ACTIVITY -> ActivityScreen(onBack = ::goBack, downloadsOnly = true)
                                Destination.BACKUP -> ReiVexSettingsStyle { BrowserFavoritesBackupScreen(onBack = ::goBack) }
                                Destination.SETTINGS -> PlatformSettingsScreen(
                                    onBack = ::goBack, onTool = ::route,
                                    onSmartDownloadChange = onSmartDownloadChange,
                                )
                                else -> Unit // Browser Activity keeps its own lifecycle.
                            }
                        }
                    }
                    if (!videoPresentation) SnackbarHost(shellMessages, Modifier.align(Alignment.BottomCenter)) { item ->
                        Snackbar(
                            item,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            val navigationColors = LocalReiVexMainNavigationColors.current ?: MaterialTheme.colorScheme
            val colors = NavigationBarItemDefaults.colors(
                selectedIconColor = navigationColors.onSecondaryContainer,
                selectedTextColor = navigationColors.onSurface,
                indicatorColor = navigationColors.secondaryContainer,
                unselectedIconColor = navigationColors.onSurfaceVariant,
                unselectedTextColor = navigationColors.onSurfaceVariant,
            )
            // Keep the player composition alive when the host resizes into a PiP window.
            val latestBody by rememberUpdatedState(body)
            val movableBody = remember { movableContentOf<Modifier> { modifier -> latestBody(modifier) } }
            if (rail && !videoPresentation) {
                Row(Modifier.fillMaxSize()) {
                    NavigationRail(containerColor = navigationColors.surfaceContainer) {
                        primaryRoutes.forEach { entry ->
                            NavigationRailItem(
                                selected = active == entry, onClick = { route(entry) },
                                icon = { Icon(entry.icon, contentDescription = null) },
                                label = { PrimaryRouteLabel(entry) },
                                colors = NavigationRailItemDefaults.colors(
                                    indicatorColor = navigationColors.secondaryContainer,
                                    selectedIconColor = navigationColors.onSecondaryContainer,
                                    selectedTextColor = navigationColors.onSurface,
                                    unselectedIconColor = navigationColors.onSurfaceVariant,
                                ),
                            )
                        }
                    }
                    movableBody(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    movableBody(Modifier.weight(1f).fillMaxWidth())
                    // Keep editors/scanners focused, especially while the keyboard is open.
                    if (!videoPresentation && destination !in setOf(Destination.BACKUP, Destination.BATCH, Destination.INTEGRITY, Destination.LINK_CHECK, Destination.MEDIA_CONVERSION, Destination.MEDIA_INSPECTION, Destination.TEXT_EDITOR, Destination.REMOTE_ZIP, Destination.WEBDAV_TOOL, Destination.SFTP_TOOL, Destination.FTPS_TOOL)) {
                        NavigationBar(
                            modifier = Modifier.heightIn(min = ReiVexTokens.Dimensions.bottomNavigationMinHeight),
                            containerColor = navigationColors.surfaceContainer,
                            tonalElevation = 0.dp,
                            windowInsets = WindowInsets(0, 0, 0, 0),
                        ) {
                            primaryRoutes.forEach { entry ->
                                NavigationBarItem(
                                    selected = active == entry, onClick = { route(entry) },
                                    icon = { Icon(entry.icon, contentDescription = if (labels) null else entry.label) },
                                    label = if (labels) ({ PrimaryRouteLabel(entry) }) else null,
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
private fun PrimaryRouteLabel(entry: Destination) {
    Text(entry.label, style = MaterialTheme.typography.labelMedium,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

internal data class ToolEntry(val route: Destination, val label: String = route.label)
internal data class ToolSection(val title: String, val tools: List<ToolEntry>)

internal val toolSections = listOf(
    ToolSection("Links e downloads", listOf(
        ToolEntry(Destination.BATCH, "Importar links em lote"),
        ToolEntry(Destination.LINK_CHECK, "Verificar link"),
        ToolEntry(Destination.SCHEDULED, "Agendamentos"),
    )),
    ToolSection("Arquivos e mídia", listOf(
        ToolEntry(Destination.INTEGRITY, "Verificar integridade"),
        ToolEntry(Destination.MEDIA_CONVERSION, "Converter mídia (só remux)"),
        ToolEntry(Destination.REMOTE_ZIP),
        ToolEntry(Destination.MEDIA_INSPECTION),
        ToolEntry(Destination.TEXT_EDITOR),
    )),
    ToolSection("Rede e dispositivos", listOf(
        ToolEntry(Destination.DEVICES),
        ToolEntry(Destination.WEBDAV_TOOL, "WebDAV (somente leitura)"),
        ToolEntry(Destination.SFTP_TOOL, "SFTP (somente leitura)"),
        ToolEntry(Destination.FTPS_TOOL, "FTPS (somente leitura)"),
    )),
    ToolSection("Registros", listOf(ToolEntry(Destination.ACTIVITY))),
)

@Composable
private fun ToolDirectory(onBack: () -> Unit, go: (Destination) -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 520.dp).fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item(key = "tools-header") { VexScreenHeader("Ferramentas", onBack = onBack) }
            toolSections.forEach { section ->
                item(key = section.title) {
                    val visible = section.tools.filterNot {
                        it.route == Destination.REMOTE_ZIP && Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                    }
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        VexSectionLabel(section.title, modifier = Modifier.padding(bottom = 8.dp))
                        if (section.title == "Rede e dispositivos") Text(
                            "Downloads por link aceitam HTTP e HTTPS. FTP simples não é aceito; " +
                                "WebDAV, SFTP e FTPS servem para navegar e baixar, sem enviar, apagar ou renomear arquivos remotos.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        visible.forEach { entry ->
                            VexNavigationRow(entry.route.icon, entry.label) { go(entry.route) }
                        }
                    }
                }
            }
        }
    }
}
