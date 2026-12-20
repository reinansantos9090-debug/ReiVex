package com.reivex.browser.settings

import com.reivex.browser.ui.components.VexAlertDialog
import android.Manifest
import android.content.Intent
import com.reivex.browser.portability.TransferPreferencesBackupScreen
import com.reivex.browser.downloads.TransferLocalStatsScreen
import com.reivex.browser.downloads.DownloadBrowserActivity
import com.reivex.browser.downloads.DownloadsActivity
import com.reivex.browser.feeds.FeedsScreen
import com.reivex.browser.torrentsearch.TorrentSearchScreen
import com.reivex.browser.torrent.TorrentActivity
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Web
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.rounded.ViewList
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SignalWifi4Bar
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.ManageSearch
import androidx.compose.material.icons.rounded.ManageAccounts
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Https
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.FilterAltOff
import androidx.compose.material.icons.rounded.FileDownloadDone
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Domain
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Difference
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.Cookie
import androidx.compose.material.icons.rounded.ContentPasteSearch
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RssFeed
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderSpecial
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Build as OutlinedBuild
import androidx.compose.material.icons.outlined.FileDownload as OutlinedFileDownload
import androidx.compose.material.icons.outlined.Folder as OutlinedFolder
import androidx.compose.material.icons.outlined.Info as OutlinedInfo
import androidx.compose.material.icons.outlined.Language as OutlinedLanguage
import androidx.compose.material.icons.outlined.SettingsApplications as OutlinedSettingsApplications
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.BuildConfig
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import com.reivex.browser.dashboard.Destination
import com.reivex.browser.downloads.DownloadAdvancedScreen
import com.reivex.browser.downloads.DownloadSettingsPage
import com.reivex.browser.downloads.DownloadSettingsScreen
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.SmartDownloadClipboard
import com.reivex.browser.downloads.DownloadPresentationSettingsScreen
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.proxy.DownloadProxySettingsScreen
import com.reivex.browser.overlay.DownloadProgressOverlaySettings
import com.reivex.browser.ui.components.ReiVexSettingsTransition
import com.reivex.browser.ui.theme.LocalReiVexLegacyBrowserChrome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun SettingsTarget.downloadPage(): DownloadSettingsPage? = when (this) {
    SettingsTarget.QUEUE -> DownloadSettingsPage.TRANSFERS
    SettingsTarget.NETWORK -> DownloadSettingsPage.NETWORK
    SettingsTarget.FOLDER -> DownloadSettingsPage.DESTINATION
    SettingsTarget.LINK_AUTH -> DownloadSettingsPage.LINK_PROFILE
    SettingsTarget.SITE_DISPLAY -> DownloadSettingsPage.BROWSER_APPEARANCE
    SettingsTarget.ADS -> DownloadSettingsPage.BROWSER
    else -> null
}

private fun SettingsGroup.icon(): ImageVector = when (this) {
    SettingsGroup.GENERAL -> Icons.Outlined.OutlinedSettingsApplications
    SettingsGroup.DOWNLOADS -> Icons.Outlined.OutlinedFileDownload
    SettingsGroup.BROWSER -> Icons.Outlined.OutlinedLanguage
    SettingsGroup.TOOLS -> Icons.Outlined.OutlinedBuild
    SettingsGroup.STORAGE -> Icons.Outlined.OutlinedFolder
    SettingsGroup.ABOUT -> Icons.Outlined.OutlinedInfo
}

/** The same action has the same icon in the menu, search and submenu. */
internal fun SettingsTarget.icon(): ImageVector = when (this) {
    SettingsTarget.APPEARANCE -> Icons.Rounded.Palette
    SettingsTarget.QUICK_TILES -> Icons.Rounded.DashboardCustomize
    SettingsTarget.DOWNLOAD_DISPLAY -> Icons.Rounded.ViewList
    SettingsTarget.PROGRESS_OVERLAY -> Icons.Rounded.OpenInNew
    SettingsTarget.VIDEO_PLAYER -> Icons.Rounded.PlayCircle
    SettingsTarget.PASSWORD_GENERATOR -> Icons.Rounded.Password
    SettingsTarget.SITE_MANAGER -> Icons.Rounded.Public
    SettingsTarget.SITE_DISPLAY -> Icons.Rounded.Web
    SettingsTarget.NOTIFICATIONS -> Icons.Rounded.Notifications
    SettingsTarget.ACTIVITY -> Icons.Rounded.History
    SettingsTarget.TORRENT -> Icons.Rounded.Hub
    SettingsTarget.TORRENT_SEARCH -> Icons.Rounded.ManageSearch
    SettingsTarget.QUEUE -> Icons.Rounded.FormatListNumbered
    SettingsTarget.NETWORK -> Icons.Rounded.SignalWifi4Bar
    SettingsTarget.DOWNLOAD_PROXY -> Icons.Rounded.Router
    SettingsTarget.STATS -> Icons.Rounded.QueryStats
    SettingsTarget.SMART -> Icons.Rounded.AutoAwesome
    SettingsTarget.FEEDS -> Icons.Rounded.RssFeed
    SettingsTarget.LINK_AUTH -> Icons.Rounded.VpnKey
    SettingsTarget.FOLDER -> Icons.Rounded.FolderOpen
    SettingsTarget.CUSTOM_CATEGORIES -> Icons.Rounded.FolderSpecial
    SettingsTarget.ADVANCED -> Icons.Rounded.Tune
    SettingsTarget.PROFILES -> Icons.Rounded.ManageAccounts
    SettingsTarget.ADS -> Icons.Rounded.GppGood
    SettingsTarget.HTTPS_FIRST -> Icons.Rounded.Https
    SettingsTarget.PRIVACY -> Icons.Rounded.PrivacyTip
    SettingsTarget.FAVORITES_BACKUP -> Icons.Rounded.BookmarkAdded
    SettingsTarget.BATCH -> Icons.Rounded.PlaylistAdd
    SettingsTarget.LINK_CHECK -> Icons.Rounded.Link
    SettingsTarget.INTEGRITY -> Icons.Rounded.FactCheck
    SettingsTarget.SCHEDULE -> Icons.Rounded.EventAvailable
    SettingsTarget.DEVICES -> Icons.Rounded.Devices
    SettingsTarget.SPACE -> Icons.Rounded.Storage
    SettingsTarget.CLEANUP -> Icons.Rounded.CleaningServices
    SettingsTarget.TRANSFER_BACKUP -> Icons.Rounded.CloudUpload
    SettingsTarget.ABOUT -> Icons.Rounded.Info
}

internal fun BrowserDataControl.icon(): ImageVector = when (this) {
    BrowserDataControl.COOKIES -> Icons.Rounded.Cookie
    BrowserDataControl.SITES -> Icons.Rounded.Dns
    BrowserDataControl.SITE_DOMAIN -> Icons.Rounded.Domain
    BrowserDataControl.CACHE -> Icons.Rounded.Cached
}

@Composable
internal fun PlatformSettingsScreen(
    onBack: () -> Unit,
    onTool: (Destination) -> Unit,
    onSmartDownloadChange: () -> Unit = {},
) = ReiVexSettingsStyle { PlatformSettingsContent(onBack, onTool, onSmartDownloadChange) }

@Composable
private fun PlatformSettingsContent(onBack: () -> Unit, onTool: (Destination) -> Unit, onSmartDownloadChange: () -> Unit) {
    var group by rememberSaveable { mutableStateOf<SettingsGroup?>(null) }
    var target by rememberSaveable { mutableStateOf<SettingsTarget?>(null) }
    var previousTarget by rememberSaveable { mutableStateOf<SettingsTarget?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(query.isNotBlank()) }
    var requestSearchFocus by remember { mutableStateOf(false) }
    var browserSearchOpen by rememberSaveable { mutableStateOf(false) }
    var requestBrowserSearchFocus by remember { mutableStateOf(false) }
    var browserQuery by rememberSaveable { mutableStateOf("") }
    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val holder = rememberSaveableStateHolder()
    var returning by remember { mutableStateOf(false) }

    fun back() {
        failure = null
        when {
            target != null -> { returning = true; target = previousTarget; previousTarget = null }
            group == SettingsGroup.BROWSER && browserSearchOpen -> {
                browserSearchOpen = false
                browserQuery = ""
            }
            group != null -> { returning = true; group = null }
            searchOpen -> { searchOpen = false; query = "" }
            else -> onBack()
        }
    }

    fun launch(intent: Intent) {
        failure = runCatching { context.startActivity(intent) }.exceptionOrNull()
            ?.let { "Não foi possível abrir esta tela neste aparelho." }
    }

    fun open(item: SettingsTarget) {
        failure = null
        when (item) {
            SettingsTarget.TORRENT -> launch(Intent(context, TorrentActivity::class.java).putExtra(TorrentActivity.EXTRA_SETTINGS, true))
            SettingsTarget.SITE_MANAGER -> launch(Intent(context, DownloadBrowserActivity::class.java)
                .putExtra(DownloadBrowserActivity.EXTRA_OPEN_SITE_MANAGER, true))
            SettingsTarget.PROFILES -> launch(Intent(context, DownloadBrowserActivity::class.java)
                .putExtra(DownloadBrowserActivity.EXTRA_OPEN_PROFILE_SETTINGS, true))
            SettingsTarget.HTTPS_FIRST -> launch(Intent(context, DownloadBrowserActivity::class.java)
                .putExtra(DownloadBrowserActivity.EXTRA_OPEN_HTTPS_SETTINGS, true))
            SettingsTarget.ACTIVITY -> onTool(Destination.ACTIVITY)
            SettingsTarget.FAVORITES_BACKUP -> onTool(Destination.BACKUP)
            SettingsTarget.BATCH -> onTool(Destination.BATCH)
            SettingsTarget.LINK_CHECK -> onTool(Destination.LINK_CHECK)
            SettingsTarget.INTEGRITY -> onTool(Destination.INTEGRITY)
            SettingsTarget.SCHEDULE -> onTool(Destination.SCHEDULED)
            SettingsTarget.DEVICES -> onTool(Destination.DEVICES)
            else -> { returning = false; previousTarget = null; target = item }
        }
    }

    BackHandler(enabled = target != null || group != null || searchOpen) { back() }
    val screen = target?.let { "item:${it.name}" } ?: group?.let { "group:${it.name}" } ?: "root"
    ReiVexSettingsTransition(screen, returning, modifier = Modifier.fillMaxSize()) { route ->
        holder.SaveableStateProvider(route) {
            when {
                route == "root" -> SettingsNavLayout(
                    "Configurações",
                    onBack = ::back,
                    largeHeader = !searchOpen,
                    rootHeading = true,
                    headerActions = {
                        if (!searchOpen) IconButton(onClick = {
                            requestSearchFocus = true
                            searchOpen = true
                        }) {
                            Icon(Icons.Rounded.Search, contentDescription = "Buscar configurações")
                        }
                    },
                ) {
                    if (searchOpen) {
                        val searchFocus = remember { FocusRequester() }
                        LaunchedEffect(requestSearchFocus) {
                            if (requestSearchFocus) {
                                searchFocus.requestFocus()
                                requestSearchFocus = false
                            }
                        }
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it.take(120); failure = null },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
                                .focusRequester(searchFocus),
                            label = { Text("Buscar nas configurações") },
                            singleLine = true,
                            trailingIcon = if (query.isBlank()) null else ({
                                TextButton(onClick = { query = ""; failure = null }) { Text("Limpar") }
                            }),
                        )
                    }
                    failure?.let { Text(it, Modifier.padding(20.dp), color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall) }
                    if (query.isBlank()) {
                        SettingsGroup.entries.forEach { item ->
                            SettingsCategoryRow(item.icon(), item.label, item.preview) {
                                failure = null
                                if (item == SettingsGroup.ABOUT) open(SettingsTarget.ABOUT)
                                else { returning = false; group = item }
                            }
                        }
                    } else {
                        val results = findSettingsTargets(query)
                        if (results.isEmpty()) Text("Nenhuma configuração encontrada.", Modifier.padding(20.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        results.forEach { item -> SettingsFlatRow(item.icon(), item.title, item.description) { open(item) } }
                    }
                }
                route.startsWith("group:") -> {
                    val page = SettingsGroup.valueOf(route.removePrefix("group:"))
                    val isBrowser = page == SettingsGroup.BROWSER
                    SettingsNavLayout(page.label, onBack = ::back, headerActions = {
                        if (isBrowser && !browserSearchOpen) IconButton(onClick = {
                            requestBrowserSearchFocus = true
                            browserSearchOpen = true
                        }) {
                            Icon(Icons.Rounded.Search, contentDescription = "Buscar configurações do navegador")
                        }
                    }) {
                        if (isBrowser && browserSearchOpen) {
                            val searchFocus = remember { FocusRequester() }
                            LaunchedEffect(requestBrowserSearchFocus) {
                                if (requestBrowserSearchFocus) {
                                    searchFocus.requestFocus()
                                    requestBrowserSearchFocus = false
                                }
                            }
                            OutlinedTextField(
                                value = browserQuery,
                                onValueChange = { browserQuery = it.take(120); failure = null },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
                                    .focusRequester(searchFocus),
                                label = { Text("Buscar configurações do navegador") },
                                singleLine = true,
                                trailingIcon = if (browserQuery.isBlank()) null else ({
                                    TextButton(onClick = { browserQuery = ""; failure = null }) { Text("Limpar") }
                                }),
                            )
                        }
                        failure?.let { SettingsMessage(it, error = true) }
                        if (isBrowser && browserQuery.isNotBlank()) {
                            val results = findBrowserSettingsTargets(browserQuery)
                            if (results.isEmpty()) Text("Nenhuma configuração do navegador encontrada.",
                                Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            results.forEach { item -> SettingsFlatRow(item.icon(), item.title, item.description) { open(item) } }
                        } else page.sections.forEach { section ->
                            SettingsSectionLabel(section.title)
                            section.targets.forEach { item ->
                                SettingsFlatRow(item.icon(), item.title, item.description) { open(item) }
                            }
                        }
                    }
                }
                else -> when (val item = SettingsTarget.valueOf(route.removePrefix("item:"))) {
                    SettingsTarget.SMART -> SmartDownloadSettings(::back, onSmartDownloadChange)
                    SettingsTarget.NOTIFICATIONS -> DownloadOutcomeNotificationSettings(::back)
                    SettingsTarget.SPACE -> StorageSettings(::back)
                    SettingsTarget.CLEANUP -> StorageSettings(::back, cleanupOnly = true)
                    SettingsTarget.FEEDS -> FeedsScreen(::back) { title, url, _ ->
                        val intent = if (url.startsWith("magnet:", ignoreCase = true))
                            Intent(Intent.ACTION_VIEW, Uri.parse(url), context, TorrentActivity::class.java)
                        else Intent(context, DownloadsActivity::class.java)
                            .putExtra("downloadUrl", url).putExtra(Intent.EXTRA_TITLE, title.take(180))
                        context.startActivity(intent)
                    }
                    SettingsTarget.TORRENT_SEARCH -> TorrentSearchScreen(::back) { magnet ->
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(magnet), context, TorrentActivity::class.java))
                    }
                    SettingsTarget.STATS -> TransferLocalStatsScreen(::back)
                    SettingsTarget.TRANSFER_BACKUP -> TransferPreferencesBackupScreen(::back)
                    SettingsTarget.APPEARANCE -> AppAppearanceSettings(::back)
                    SettingsTarget.DOWNLOAD_DISPLAY -> DownloadPresentationSettingsScreen(::back)
                    SettingsTarget.CUSTOM_CATEGORIES -> com.reivex.browser.downloads.DownloadCustomCategorySettings(::back)
                    SettingsTarget.PROGRESS_OVERLAY -> DownloadProgressOverlaySettings(::back)
                    SettingsTarget.DOWNLOAD_PROXY -> DownloadProxySettingsScreen(::back)
                    SettingsTarget.VIDEO_PLAYER -> VideoPlaybackSettings(::back)
                    SettingsTarget.QUICK_TILES -> QuickSettingsTileSettings(::back)
                    SettingsTarget.ADVANCED -> DownloadAdvancedScreen(::back) {
                        returning = false
                        previousTarget = SettingsTarget.ADVANCED
                        target = SettingsTarget.ADS
                    }
                    SettingsTarget.PRIVACY -> BrowserPrivacySettings(::back)
                    SettingsTarget.PASSWORD_GENERATOR -> com.reivex.browser.settings.credentials.CredentialsGeneratorScreen(::back)
                    SettingsTarget.ABOUT -> AboutSettings(::back)
                    else -> item.downloadPage()?.let { DownloadSettingsScreen(page = it, onBack = ::back) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsNavLayout(
    title: String,
    onBack: () -> Unit,
    compactHeader: Boolean = false,
    largeHeader: Boolean = true,
    rootHeading: Boolean = false,
    headerActions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val legacy = LocalReiVexLegacyBrowserChrome.current
    val contentWidth = if (legacy) 760.dp else 520.dp
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (!legacy && largeHeader && !compactHeader && maxHeight >= 480.dp) {
            val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
            Scaffold(
                modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val currentTypography = MaterialTheme.typography
                        val headingTypography = if (rootHeading) remember(currentTypography) {
                            currentTypography.copy(headlineMedium = currentTypography.displaySmall)
                        } else currentTypography
                        MaterialTheme(typography = headingTypography) {
                            LargeTopAppBar(
                            modifier = Modifier.widthIn(max = contentWidth).fillMaxWidth(),
                            title = { Text(title, modifier = Modifier.semantics { heading() }) },
                            navigationIcon = {
                                IconButton(onClick = onBack) {
                                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Voltar")
                                }
                            },
                            actions = headerActions,
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background,
                                scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                            ),
                            windowInsets = WindowInsets(0, 0, 0, 0),
                            scrollBehavior = scrollBehavior,
                            expandedHeight = TopAppBarDefaults.LargeAppBarExpandedHeight + if (rootHeading) 24.dp else 0.dp,
                            )
                        }
                    }
                },
            ) { inner ->
                Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier.widthIn(max = contentWidth).fillMaxSize()
                            .verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                        content = content,
                    )
                }
            }
        } else {
            Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = contentWidth).fillMaxWidth()) {
                    SettingsHeader(title, onBack = onBack, compact = compactHeader, actions = headerActions)
                }
                Column(Modifier.weight(1f).widthIn(max = contentWidth).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(bottom = 24.dp), content = content)
            }
        }
    }
}

@Composable
private fun SmartDownloadSettings(onBack: () -> Unit, onChange: () -> Unit) {
    val context = LocalContext.current
    val smart = remember(context) { SmartDownloadClipboard(context.applicationContext) }
    var enabled by remember { mutableStateOf(smart.isEnabled()) }
    var notification by remember { mutableStateOf(smart.showsNotification()) }
    var all by remember { mutableStateOf(smart.acceptsAllLinks()) }
    var excluded by remember { mutableStateOf(smart.excludedExtensions()) }
    var editExtensions by rememberSaveable { mutableStateOf(false) }
    var draftExtensions by rememberSaveable { mutableStateOf("") }
    var denied by remember { mutableStateOf(false) }
    var openPages by remember { mutableStateOf(smart.opensBrowser()) }
    var skipEditor by remember { mutableStateOf(smart.skipsEditor()) }
    var reviewDuplicates by remember { mutableStateOf(smart.reviewsDuplicates()) }
    var autoStart by remember { mutableStateOf(smart.startsAutomatically()) }
    var renameDistinct by remember { mutableStateOf(smart.renamesDistinctFiles()) }
    var quiet by remember { mutableStateOf(smart.silencesStatus()) }
    var vibrate by remember { mutableStateOf(smart.vibrates()) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        denied = !allowed
        if (!allowed) {
            notification = false
            smart.setNotification(false)
        }
        onChange()
    }
    SettingsPageLayout("Download inteligente", onBack) {
        SettingsSectionLabel("Detecção de links")
        SmartSwitch(Icons.Rounded.ContentPasteSearch, "Detectar links copiados", "Nada começa só por copiar um link. Escolha o que fazer com a sugestão.", enabled) {
            enabled = it
            smart.setEnabled(it)
            onChange()
        }
        SmartSwitch(Icons.Rounded.NotificationsActive, "Notificações e atalho",
            if (Build.VERSION.SDK_INT < 29) "Mantém a detecção em segundo plano enquanto a notificação estiver ativa."
            else "Mostra avisos de links detectados e um atalho para conferir o link copiado.",
            notification,
            enabled,
        ) { choice ->
            notification = choice
            smart.setNotification(choice)
            denied = false
            if (choice && Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else onChange()
        }
        if (denied) SettingsMessage("Notificações não permitidas. A detecção dentro do ReiVex continua disponível.")
        SmartSwitch(Icons.Rounded.Link, "Sugerir qualquer link", "Inclui URLs sem extensão e páginas; desligado, sugere só arquivos reconhecidos.", all, enabled) {
            all = it
            smart.setAllLinks(it)
            onChange()
        }
        SettingsSectionLabel("Ações automáticas")
        SmartSwitch(Icons.Rounded.Public, "Abrir páginas no navegador", "Abre endereços reconhecidos como páginas no navegador integrado.", openPages, enabled) {
            openPages = it; smart.setOpenBrowser(it); onChange()
        }
        SmartSwitch(Icons.Rounded.SkipNext, "Pular editor de download", "Adiciona arquivos HTTPS reconhecidos com as opções padrão. Links com acesso especial continuam no editor.", skipEditor, enabled) {
            skipEditor = it; smart.setSkipEditor(it); onChange()
        }
        SmartSwitch(Icons.Rounded.Difference, "Revisar links repetidos", "Abre o editor para decidir. Desligado, mantém a entrada existente sem reiniciar nem sobrescrever.", reviewDuplicates, enabled && skipEditor) {
            reviewDuplicates = it; smart.setReviewDuplicates(it)
        }
        SmartSwitch(Icons.Rounded.PlayArrow, "Iniciar automaticamente", "Depois de confirmar a inclusão sem editor. Desligado, o item fica pausado até você tocar em iniciar.", autoStart, enabled && skipEditor) {
            autoStart = it; smart.setAutoStart(it)
        }
        SmartSwitch(Icons.Rounded.DriveFileRenameOutline, "Renomear arquivos diferentes", "Sugere um nome numerado nos downloads novos quando o tamanho exato difere de um arquivo salvo com o mesmo nome.", renameDistinct) {
            renameDistinct = it; smart.setRenameDistinct(it)
        }
        SettingsSectionLabel("Avisos")
        SmartSwitch(Icons.Rounded.Vibration, "Vibrar ao detectar link", "Usa o retorno tátil do Android quando aparece uma sugestão no ReiVex.", vibrate, enabled) {
            vibrate = it; smart.setVibration(it)
        }
        SmartSwitch(Icons.Rounded.NotificationsOff, "Silenciar avisos extras", "Oculta avisos extras de inclusão e falha. Mantém os registros, as conclusões e o progresso exigido pelo Android.", quiet) {
            quiet = it; smart.setQuietStatus(it)
        }
        SettingsSectionLabel("Extensões")
        SettingsActionRow("Extensões ignoradas", excluded.ifBlank { "Nenhuma" }, enabled = enabled, icon = Icons.Rounded.FilterAltOff) {
            draftExtensions = excluded
            editExtensions = true
        }

        SettingsSectionLabel("Séries e episódios")
        SettingsMessage("O ReiVex usa o título e o número do episódio no nome sugerido quando consegue identificá-los.")
        if (Build.VERSION.SDK_INT >= 29) SettingsMessage(
            "No Android 10 ou mais novo, o ReiVex só pode ler a área de transferência com a janela em foco. Enquanto estiver em outro app, toque no atalho da notificação ou use Compartilhar → ReiVex."
        )
    }
    if (editExtensions) VexAlertDialog(
        onDismissRequest = { editExtensions = false },
        title = { Text("Extensões ignoradas") },
        text = {
            OutlinedTextField(
                value = draftExtensions,
                onValueChange = { draftExtensions = it.take(256) },
                label = { Text("Extensões") },
                supportingText = { Text("Exemplo: jpg, png, apk") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = {
                excluded = draftExtensions
                smart.setExcludedExtensions(excluded)
                editExtensions = false
            }) { Text("Salvar") }
        },
        dismissButton = { TextButton(onClick = { editExtensions = false }) { Text("Cancelar") } },
    )
}

@Composable
private fun SmartSwitch(icon: ImageVector, title: String, description: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    SettingsToggleRow(title, description, checked, enabled, icon = icon, onChange = onChange)
}

@Composable
private fun SettingsPageLayout(
    title: String,
    onBack: () -> Unit,
    scroll: androidx.compose.foundation.ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader(title = title, onBack = onBack)
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(scroll)
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

@Composable
private fun SettingsMessage(message: String, error: Boolean = false) {
    Text(
        message,
        modifier = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private data class StorageDetails(
    val favicons: Long,
    val databases: Long,
    val platform: PlatformStorageUsage?,
    val externalFiles: Long?,
)

@Composable
private fun StorageSettings(onBack: () -> Unit, cleanupOnly: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val faviconDir = remember(context) { File(context.filesDir, "browser-favicons") }
    val completedBytes = if (!cleanupOnly) {
        val rows by DownloadSnapshots.items.collectAsStateWithLifecycle()
        remember(rows) { rows.asSequence().filter { it.state == "COMPLETE" }.sumOf { it.bytes.coerceIn(0, 4_398_046_511_104L) } }
    } else 0L
    val scope = rememberCoroutineScope()
    var details by remember { mutableStateOf<StorageDetails?>(null) }
    var loading by remember { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var cleaning by remember { mutableStateOf(false) }
    var measurementFailed by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(context, refresh, cleanupOnly) {
        if (cleanupOnly) return@LaunchedEffect
        loading = true
        measurementFailed = false
        try {
            details = withContext(Dispatchers.IO) {
                DownloadSnapshots.refresh(context)
                val icons = faviconDir.listFiles().orEmpty().filter { it.isFile && it.extension == "png" }.sumOf { it.length() }
                val db = context.databaseList().sumOf { context.getDatabasePath(it).length() }
                StorageDetails(icons, db, readOwnStorageUsage(context), measureExternalAppFiles(context.getExternalFilesDirs(null).filterNotNull()))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            measurementFailed = true
        } finally {
            loading = false
        }
    }
    fun formatted(size: Long) = Formatter.formatFileSize(context, size)

    SettingsPageLayout(if (cleanupOnly) "Limpar itens locais" else "Espaço do ReiVex", onBack) {
        if (!cleanupOnly) {
            val usage = details?.platform
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                measurementFailed -> SettingsMessage("Não foi possível calcular o espaço ocupado.", error = true)
                usage != null -> {
                    StorageLine(Icons.Rounded.Storage, "Espaço neste volume", formatted(usage.total))
                    StorageLine(Icons.Rounded.Android, "Aplicativo instalado", formatted(usage.app))
                    StorageLine(Icons.Rounded.SdStorage, "Dados locais sem cache", formatted(usage.dataWithoutCache))
                    StorageLine(Icons.Rounded.Cached, "Cache total", formatted(usage.cache))
                }
                else -> SettingsMessage("O Android não disponibilizou o total de armazenamento neste aparelho.")
            }
            if (!measurementFailed) details?.let {
                StorageLine(Icons.Rounded.FolderOpen, "Dados nas pastas externas do app", it.externalFiles?.let(::formatted) ?: "Indisponível")
                StorageLine(Icons.Rounded.Dns, "Arquivos dos bancos locais", formatted(it.databases))
                StorageLine(Icons.Rounded.Image, "Ícones locais do navegador", formatted(it.favicons))
            }
            TextButton(onClick = { refresh++ }, enabled = !loading && !cleaning) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Atualizar medição")
            }

            SettingsSectionLabel("Downloads e backups")
            StorageLine(Icons.Rounded.FileDownloadDone, "Downloads concluídos (tamanho registrado)", formatted(completedBytes))
            SettingsMessage("O aplicativo não mede os backups fora do local escolhido para exportação.")
        } else {
            SettingsSectionLabel("Ícones dos sites")
            SettingsMessage("Remove apenas os ícones guardados neste aparelho. Favoritos, sessões e downloads são preservados.")
            OutlinedButton(onClick = { confirm = true }, enabled = !cleaning) {
                Icon(Icons.Rounded.CleaningServices, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Limpar ícones locais")
            }
            feedback?.let { SettingsMessage(it) }
        }
    }

    if (confirm) VexAlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Limpar ícones dos sites?") },
        text = { Text("Remove apenas ícones locais. Não apaga favoritos, sessões, dados dos sites nem downloads.") },
        confirmButton = { TextButton(onClick = {
            confirm = false
            cleaning = true
            feedback = null
            scope.launch {
                try {
                    val failures = withContext(Dispatchers.IO) {
                        faviconDir.listFiles().orEmpty().count { it.isFile && it.extension == "png" && !it.delete() }
                    }
                    feedback = if (failures == 0) "Ícones locais limpos." else "Alguns ícones locais não puderam ser removidos."
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    feedback = "Não foi possível limpar os ícones locais."
                } finally {
                    cleaning = false
                    refresh++
                }
            }
        }) { Text("Limpar ícones") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancelar") } },
    )
}

@Composable
private fun StorageLine(icon: ImageVector, label: String, value: String) {
    SettingsActionRow(label, value, icon = icon)
}

private data class BrowserPrivacyConfirmation(
    val control: BrowserDataControl,
    val profileId: String?,
    val profileLabel: String?,
)

@Composable
private fun BrowserPrivacySettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val profileRepository = remember(context) { BrowserProfileRepository(context) }
    val scope = rememberCoroutineScope()
    var confirmation by remember { mutableStateOf<BrowserPrivacyConfirmation?>(null) }
    var siteInput by remember { mutableStateOf("") }
    var clearing by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    SettingsPageLayout("Privacidade do navegador", onBack) {
        SettingsSectionLabel(
            "Limpeza seletiva",
            "Cookies e dados de sites são limpos no perfil selecionado; o cache vale para todos os perfis.",
        )
        BrowserDataControl.entries.forEach { item ->
            SettingsActionRow(item.label, item.effect, enabled = !clearing, icon = item.icon()) {
                feedback = null
                siteInput = ""
                if (item == BrowserDataControl.CACHE) {
                    confirmation = BrowserPrivacyConfirmation(item, profileId = null, profileLabel = null)
                } else {
                    val profile = profileRepository.selectedProfileOrNull()
                    confirmation = BrowserPrivacyConfirmation(item, profile?.id, profile?.label)
                }
            }
        }
        feedback?.let { SettingsMessage(it, error = failed) }
    }

    confirmation?.let { selected ->
        val isDomain = selected.control == BrowserDataControl.SITE_DOMAIN
        val site = if (isDomain) normalizeSiteForDeletion(siteInput) else null
        val canConfirm = !clearing && (selected.control == BrowserDataControl.CACHE ||
            (selected.profileId != null && (!isDomain || site != null)))
        val profileSuffix = selected.profileLabel?.let { " — " + it }.orEmpty()
        val confirmationText = buildString {
            append(selected.control.effect)
            selected.profileLabel?.let {
                append(" Perfil selecionado: ")
                append(it)
                append(".")
            }
            append(" Arquivos baixados e favoritos não serão apagados.")
        }
        VexAlertDialog(
            onDismissRequest = { if (!clearing) confirmation = null },
            title = { Text("Limpar: " + selected.control.label + profileSuffix + "?") },
            icon = { Icon(selected.control.icon(), contentDescription = null) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (isDomain) {
                        OutlinedTextField(
                            value = siteInput, onValueChange = { siteInput = it.take(2048) },
                            label = { Text("Domínio ou endereço do site") },
                            placeholder = { Text("exemplo.com") },
                            leadingIcon = { Icon(Icons.Rounded.Link, contentDescription = null) },
                            isError = siteInput.isNotBlank() && site == null,
                            supportingText = {
                                Text(
                                    if (siteInput.isNotBlank() && site == null)
                                        "Informe um domínio válido, como exemplo.com."
                                    else "Exemplo: exemplo.com"
                                )
                            },
                            singleLine = true, enabled = !clearing,
                        )
                    }
                    val label = selected.profileLabel
                    Text(when {
                        selected.control != BrowserDataControl.CACHE && label == null ->
                            "Não foi possível identificar o perfil selecionado. Nenhum dado será apagado."
                        isDomain && label != null && site != null -> siteDeletionConfirmation(site, label)
                        else -> confirmationText
                    })
                }
            },
            confirmButton = { TextButton(enabled = canConfirm, onClick = {
                clearing = true
                feedback = null
                failed = false
                scope.launch {
                    try {
                        feedback = if (isDomain) {
                            clearSelectedSiteData(context, requireNotNull(site), requireNotNull(selected.profileId))
                        } else clearBrowserData(context, selected.control, selected.profileId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: BrowserDataUnsupportedException) {
                        failed = true
                        feedback = "Este tipo de dado não pode ser limpo neste aparelho. Nenhum dado foi apagado."
                    } catch (_: Exception) {
                        failed = true
                        feedback = "Não foi possível limpar esses dados neste aparelho."
                    } finally {
                        clearing = false
                        confirmation = null
                    }
                }
            }) { Text("Confirmar limpeza") } },
            dismissButton = { TextButton(enabled = !clearing, onClick = { confirmation = null }) { Text("Cancelar") } },
        )
    }
}

private enum class AboutPage(val title: String) {
    HOME("Sobre"),
    PRIVACY("Privacidade e tratamento de dados"),
    CREDITS("Licenças e créditos"),
    APACHE("Apache License 2.0"),
}

@Composable
private fun AboutSettings(onBack: () -> Unit) {
    val uri = LocalUriHandler.current
    var failure by remember { mutableStateOf<String?>(null) }
    var page by rememberSaveable { mutableStateOf(AboutPage.HOME) }
    fun open(url: String) {
        failure = runCatching { uri.openUri(url) }.exceptionOrNull()?.let { "Não foi possível abrir o link." }
    }
    fun back() {
        when (page) {
            AboutPage.HOME -> onBack()
            AboutPage.APACHE -> page = AboutPage.CREDITS
            else -> page = AboutPage.HOME
        }
    }
    BackHandler(enabled = page != AboutPage.HOME, onBack = ::back)
    key(page) {
        SettingsPageLayout(page.title, onBack = ::back) {
            when (page) {
                AboutPage.HOME -> {
                    Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("ReiVex", style = MaterialTheme.typography.headlineMedium)
                        Text("Versão ${BuildConfig.VERSION_NAME} · Compilação ${BuildConfig.VERSION_CODE}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    SettingsMessage("Código ReiVex sob Apache-2.0. Componentes de terceiros têm suas próprias licenças.")
                    SettingsFlatRow(Icons.Rounded.Info, "Licenças e créditos") { page = AboutPage.CREDITS }
                    SettingsFlatRow(Icons.Rounded.Build, "Repositório oficial") { open("https://github.com/reinansantos9090-debug/ReiVex") }
                    SettingsFlatRow(Icons.Rounded.Archive, "Compilações (GitHub Actions)", "Artefatos de CI, não versões publicadas") { open("https://github.com/reinansantos9090-debug/ReiVex/actions") }
                    SettingsFlatRow(Icons.Rounded.Shield, "Privacidade e tratamento de dados") { page = AboutPage.PRIVACY }
                    failure?.let { SettingsMessage(it, error = true) }
                }
                AboutPage.PRIVACY -> {
                    SettingsSectionLabel("Como o ReiVex trata os dados")
                    SettingsMessage("A fila, o histórico e as preferências ficam neste aparelho. O ReiVex não tem conta própria ou sincronização automática.")
                    SettingsMessage("O navegador envia as requisições aos sites que você abre. A sessão privada, quando compatível, não entra no histórico comum e não torna você anônimo.")
                    SettingsMessage("Checar link só consulta o servidor após sua ação, sem reutilizar a sessão do navegador. A verificação de arquivos funciona localmente.")
                    SettingsMessage("Feeds consultam apenas as fontes que você cadastrar. Uma pesquisa de torrents envia o termo apenas ao provedor informado; a chave não é salva.")
                    SettingsMessage("Backups de favoritos e presets de transferência não incluem senhas, cookies ou histórico privado. Escolha com cuidado onde guardar o arquivo.")
                }
                AboutPage.CREDITS -> {
                    SettingsFlatRow(Icons.Rounded.Archive, "Apache License 2.0") { page = AboutPage.APACHE }
                    AboutLegalAsset("licenses/REIVEX-NOTICE.txt")
                }
                AboutPage.APACHE -> AboutLegalAsset("licenses/REIVEX-Apache-2.0.txt")
            }
        }
    }
}

@Composable
private fun AboutLegalAsset(path: String) {
    val assets = LocalContext.current.assets
    val contents by produceState<Result<String>?>(null, assets, path) {
        value = withContext(Dispatchers.IO) {
            try {
                Result.success(assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() })
            } catch (failure: java.io.IOException) {
                Result.failure(failure)
            }
        }
    }
    val result = contents
    when {
        result == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        result.isFailure -> SettingsMessage("Não foi possível ler o arquivo de licença neste APK.", error = true)
        else -> SelectionContainer {
            Text(
                result.getOrThrow(),
                modifier = Modifier.padding(vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
