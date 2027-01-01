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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reivex.browser.downloads.DownloadBrowserActivity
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
import com.reivex.browser.portability.BrowserFavoritesBackupScreen
import com.reivex.browser.ui.theme.ReiVexApplyLightSystemBars
import com.reivex.browser.ui.theme.LocalReiVexMainNavigationColors
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import com.reivex.browser.ui.theme.ReiVexTokens
import com.reivex.browser.ui.motion.startReiVexPane
import com.reivex.browser.ui.components.ReiVexPageTransition
import com.reivex.browser.ui.components.enumNameSaver
import com.reivex.browser.ui.components.nullableEnumNameSaver
import com.reivex.browser.BuildConfig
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
        // Saved state written by another build may reference R8-obfuscated
        // Serializable enum names that no longer exist after an update;
        // restoring it crashes the first screen that reads it (Settings).
        // Discard it once per version change instead of restoring blindly.
        val shellState = getSharedPreferences("reivex_shell_state", MODE_PRIVATE)
        val versionChanged = shellState.getInt("version_code", 0) != BuildConfig.VERSION_CODE
        if (versionChanged) {
            shellState.edit().putInt("version_code", BuildConfig.VERSION_CODE).apply()
        }
        super.onCreate(if (versionChanged) null else savedInstanceState)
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
    Destination.SEARCH, Destination.CUSTOMIZE, Destination.TOOLS, Destination.MORE,
    Destination.SCHEDULED, Destination.INTEGRITY, Destination.LINK_CHECK,
    Destination.MEDIA_CONVERSION, Destination.MEDIA_INSPECTION, Destination.TEXT_EDITOR,
    Destination.REMOTE_ZIP, Destination.WEBDAV_TOOL, Destination.SFTP_TOOL,
    Destination.FTPS_TOOL, Destination.ACTIVITY, Destination.DEVICES, Destination.DEVICE_PEER)

internal fun visibleDownloadRoute(route: Destination): Destination = when {
    route in retiredRoutes || route == Destination.HOME || route == Destination.TRANSFER -> Destination.DOWNLOADS
    else -> route
}

internal val primaryRoutes = listOf(
    Destination.BROWSER, Destination.DOWNLOADS, Destination.FILES, Destination.SETTINGS,
)

internal fun selectedPrimaryRoute(route: Destination, toolParent: Destination? = null): Destination? =
    when (val visible = visibleDownloadRoute(route)) {
        in primaryRoutes -> visible
        Destination.BACKUP -> Destination.SETTINGS
        Destination.BATCH -> Destination.DOWNLOADS
        else -> Destination.DOWNLOADS
    }

internal fun shellParentRoute(route: Destination, toolParent: Destination? = null): Destination =
    when (visibleDownloadRoute(route)) {
        Destination.BACKUP -> Destination.SETTINGS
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
    var savedDestination by rememberSaveable(stateSaver = enumNameSaver(Destination.DOWNLOADS)) { mutableStateOf(Destination.DOWNLOADS) }
    val destination = visibleDownloadRoute(savedDestination)
    var openQueueInDownloads by rememberSaveable {
        mutableStateOf(savedDestination == Destination.TRANSFER)
    }
    var toolParent by rememberSaveable(stateSaver = nullableEnumNameSaver<Destination>()) { mutableStateOf<Destination?>(null) }
    var settingsParent by rememberSaveable(stateSaver = nullableEnumNameSaver<Destination>()) { mutableStateOf<Destination?>(null) }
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
                savedDestination = next
            }
        }
    }
    fun goBack() { savedDestination = shellParentRoute(destination, if (destination == Destination.SETTINGS) settingsParent else toolParent) }
    BackHandler(enabled = destination != Destination.DOWNLOADS, onBack = ::goBack)

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // Bottom inset belongs to the NavigationBar itself so its container
        // reaches the screen edge instead of looking cut above the gesture bar.
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start + WindowInsetsSides.End)
        )) {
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
                                Destination.BATCH -> DownloadBatchScreen(onBack = ::goBack)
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
                                icon = { PrimaryRouteIcon(entry) },
                                label = { PrimaryRouteLabel(entry, active == entry) },
                                colors = NavigationRailItemDefaults.colors(
                                    indicatorColor = navigationColors.secondaryContainer,
                                    selectedIconColor = navigationColors.onSecondaryContainer,
                                    selectedTextColor = navigationColors.onSurface,
                                    unselectedIconColor = navigationColors.onSurfaceVariant,
                                    unselectedTextColor = navigationColors.onSurfaceVariant,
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
                    if (!videoPresentation && destination != Destination.BACKUP) {
                        NavigationBar(
                            modifier = Modifier.heightIn(min = 80.dp),
                            containerColor = navigationColors.surfaceContainer,
                            tonalElevation = 0.dp,
                            windowInsets = WindowInsets.navigationBars,
                        ) {
                            primaryRoutes.forEach { entry ->
                                NavigationBarItem(
                                    selected = active == entry, onClick = { route(entry) },
                                    icon = { PrimaryRouteIcon(entry) },
                                    label = if (labels) ({ PrimaryRouteLabel(entry, active == entry) }) else null,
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

private val Destination.emoji: String
    get() = when (this) {
        Destination.BROWSER -> "🌐"
        Destination.DOWNLOADS -> "⬇️"
        Destination.FILES -> "📁"
        Destination.SETTINGS -> "⚙️"
        else -> "•"
    }

@Composable
private fun PrimaryRouteIcon(entry: Destination) {
    Text(entry.emoji, fontSize = 20.sp, lineHeight = 24.sp, fontFamily = FontFamily.SansSerif)
}

@Composable
private fun PrimaryRouteLabel(entry: Destination, selected: Boolean = false) {
    Text(entry.label, fontSize = 12.sp, lineHeight = 16.sp, fontFamily = FontFamily.SansSerif,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
}

