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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Build as RoundedBuild
import androidx.compose.material.icons.rounded.FileDownload as RoundedFileDownload
import androidx.compose.material.icons.rounded.Folder as RoundedFolder
import androidx.compose.material.icons.rounded.Info as RoundedInfo
import androidx.compose.material.icons.rounded.Language as RoundedLanguage
import androidx.compose.material.icons.rounded.SettingsApplications as RoundedSettingsApplications
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.BuildConfig
import com.reivex.browser.dashboard.Destination
import com.reivex.browser.downloads.DownloadAdvancedScreen
import com.reivex.browser.downloads.DownloadSettingsPage
import com.reivex.browser.downloads.DownloadSettingsScreen
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.SmartDownloadClipboard
import com.reivex.browser.downloads.DownloadPresentationSettingsScreen
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.ui.components.ReiVexPageTransition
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
    SettingsGroup.GENERAL -> Icons.Rounded.RoundedSettingsApplications
    SettingsGroup.DOWNLOADS -> Icons.Rounded.RoundedFileDownload
    SettingsGroup.BROWSER -> Icons.Rounded.RoundedLanguage
    SettingsGroup.TOOLS -> Icons.Rounded.RoundedBuild
    SettingsGroup.STORAGE -> Icons.Rounded.RoundedFolder
    SettingsGroup.ABOUT -> Icons.Rounded.RoundedInfo
}

private fun SettingsTarget.icon(): ImageVector = when (this) {
    SettingsTarget.APPEARANCE -> Icons.Filled.Palette
    SettingsTarget.QUICK_TILES, SettingsTarget.DOWNLOAD_DISPLAY, SettingsTarget.ADVANCED, SettingsTarget.VIDEO_PLAYER -> Icons.Filled.Tune
    SettingsTarget.SITE_DISPLAY, SettingsTarget.PROFILES -> Icons.Filled.Language
    SettingsTarget.NOTIFICATIONS -> Icons.Filled.Notifications
    SettingsTarget.ACTIVITY, SettingsTarget.STATS -> Icons.Filled.History
    SettingsTarget.TORRENT, SettingsTarget.QUEUE, SettingsTarget.SMART, SettingsTarget.BATCH -> Icons.Filled.Download
    SettingsTarget.NETWORK, SettingsTarget.DEVICES -> Icons.Filled.Wifi
    SettingsTarget.LINK_AUTH, SettingsTarget.PASSWORD_GENERATOR -> Icons.Filled.Key
    SettingsTarget.FOLDER -> Icons.Filled.FolderOpen
    SettingsTarget.ADS -> Icons.Filled.Shield
    SettingsTarget.PRIVACY, SettingsTarget.INTEGRITY, SettingsTarget.HTTPS_FIRST -> Icons.Filled.Security
    SettingsTarget.FAVORITES_BACKUP, SettingsTarget.TRANSFER_BACKUP -> Icons.Filled.Archive
    SettingsTarget.SPACE, SettingsTarget.CLEANUP -> Icons.Filled.Storage
    SettingsTarget.FEEDS -> Icons.Filled.RssFeed
    SettingsTarget.LINK_CHECK, SettingsTarget.TORRENT_SEARCH -> Icons.Filled.Search
    SettingsTarget.SCHEDULE -> Icons.Filled.Schedule
    SettingsTarget.ABOUT -> Icons.Filled.Info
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

    fun back() {
        failure = null
        when {
            target != null -> { target = previousTarget; previousTarget = null }
            group == SettingsGroup.BROWSER && browserSearchOpen -> {
                browserSearchOpen = false
                browserQuery = ""
            }
            group != null -> group = null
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
            else -> { previousTarget = null; target = item }
        }
    }

    BackHandler(enabled = target != null || group != null || searchOpen) { back() }
    val screen = target?.let { "item:${it.name}" } ?: group?.let { "group:${it.name}" } ?: "root"
    ReiVexPageTransition(screen, label = "Páginas de configurações", modifier = Modifier.fillMaxSize()) { route ->
        holder.SaveableStateProvider(route) {
            when {
                route == "root" -> SettingsNavLayout(
                    "Configurações",
                    onBack = ::back,
                    largeHeader = !searchOpen,
                ) {
                    if (!searchOpen) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) {
                                    requestSearchFocus = true
                                    searchOpen = true
                                }.padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Icon(Icons.Filled.Search, contentDescription = null, Modifier.size(22.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("Buscar configurações", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    } else {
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
                        Spacer(Modifier.height(8.dp))
                        SettingsGroup.entries.forEach { item ->
                            SettingsCategoryRow(item.icon(), item.label, item.preview) {
                                failure = null
                                if (item == SettingsGroup.ABOUT) open(SettingsTarget.ABOUT) else group = item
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
                            Icon(Icons.Filled.Search, contentDescription = "Buscar configurações do navegador")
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
                    SettingsTarget.VIDEO_PLAYER -> VideoPlaybackSettings(::back)
                    SettingsTarget.QUICK_TILES -> QuickSettingsTileSettings(::back)
                    SettingsTarget.ADVANCED -> DownloadAdvancedScreen(::back) {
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
    largeHeader: Boolean = false,
    headerActions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (largeHeader && maxHeight >= 520.dp) {
            val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
            Scaffold(
                modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        LargeTopAppBar(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                            title = { Text(title, modifier = Modifier.semantics { heading() }) },
                            navigationIcon = {
                                IconButton(onClick = onBack) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar")
                                }
                            },
                            actions = headerActions,
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = MaterialTheme.colorScheme.background,
                                scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                            ),
                            windowInsets = WindowInsets(0, 0, 0, 0),
                            scrollBehavior = scrollBehavior,
                        )
                    }
                },
            ) { inner ->
                Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier.widthIn(max = 760.dp).fillMaxSize()
                            .verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                        content = content,
                    )
                }
            }
        } else {
            Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                    SettingsHeader(title, onBack = onBack, compact = compactHeader, actions = headerActions)
                }
                Column(Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth()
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
        SmartSwitch("Detectar links copiados", "Nada começa só por copiar um link. Escolha o que fazer com a sugestão.", enabled) {
            enabled = it
            smart.setEnabled(it)
            onChange()
        }
        SmartSwitch(
            "Notificações e atalho",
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
        SmartSwitch("Sugerir qualquer link", "Inclui URLs sem extensão e páginas; desligado, sugere só arquivos reconhecidos.", all, enabled) {
            all = it
            smart.setAllLinks(it)
            onChange()
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SettingsSectionLabel("Ações automáticas")
        SmartSwitch("Abrir páginas no navegador", "Abre endereços reconhecidos como páginas no navegador integrado.", openPages, enabled) {
            openPages = it; smart.setOpenBrowser(it); onChange()
        }
        SmartSwitch("Pular editor de download", "Adiciona arquivos HTTPS reconhecidos com as opções padrão. Links com acesso especial continuam no editor.", skipEditor, enabled) {
            skipEditor = it; smart.setSkipEditor(it); onChange()
        }
        SmartSwitch("Revisar links repetidos", "Abre o editor para decidir. Desligado, mantém a entrada existente sem reiniciar nem sobrescrever.", reviewDuplicates, enabled && skipEditor) {
            reviewDuplicates = it; smart.setReviewDuplicates(it)
        }
        SmartSwitch("Iniciar automaticamente", "Depois de confirmar a inclusão sem editor. Desligado, o item fica pausado até você tocar em iniciar.", autoStart, enabled && skipEditor) {
            autoStart = it; smart.setAutoStart(it)
        }
        SmartSwitch("Renomear arquivos diferentes", "Sugere um nome numerado nos downloads novos quando o tamanho exato difere de um arquivo salvo com o mesmo nome.", renameDistinct) {
            renameDistinct = it; smart.setRenameDistinct(it)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SettingsSectionLabel("Avisos")
        SmartSwitch("Vibrar ao detectar link", "Usa o retorno tátil do Android quando aparece uma sugestão no ReiVex.", vibrate, enabled) {
            vibrate = it; smart.setVibration(it)
        }
        SmartSwitch("Silenciar avisos extras", "Oculta avisos extras de inclusão e falha. Mantém os registros, as conclusões e o progresso exigido pelo Android.", quiet) {
            quiet = it; smart.setQuietStatus(it)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SettingsSectionLabel("Extensões")
        ListItem(
            headlineContent = { Text("Extensões ignoradas") },
            supportingContent = { Text(excluded.ifBlank { "Nenhuma" }) },
            trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
            modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button) {
                draftExtensions = excluded
                editExtensions = true
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        )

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
private fun SmartSwitch(title: String, description: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    SettingsToggleRow(title, description, checked, enabled, onChange)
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
            Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(scroll)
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
                StorageDetails(icons, db, readOwnStorageUsage(context), if (Build.VERSION.SDK_INT >= 26) measureExternalAppFiles(context.getExternalFilesDirs(null).filterNotNull()) else null)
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
                    StorageLine("Espaço neste volume", formatted(usage.total))
                    StorageLine("Aplicativo instalado", formatted(usage.app))
                    StorageLine("Dados locais sem cache", formatted(usage.dataWithoutCache))
                    StorageLine("Cache total", formatted(usage.cache))
                }
                else -> SettingsMessage("O Android não disponibilizou o total de armazenamento neste aparelho.")
            }
            if (!measurementFailed) details?.let {
                StorageLine("Dados nas pastas externas do app", it.externalFiles?.let(::formatted) ?: "Indisponível")
                StorageLine("Arquivos dos bancos locais", formatted(it.databases))
                StorageLine("Ícones locais do navegador", formatted(it.favicons))
            }
            TextButton(onClick = { refresh++ }, enabled = !loading && !cleaning) { Text("Atualizar medição") }

            SettingsSectionLabel("Downloads e backups")
            StorageLine("Downloads concluídos (tamanho registrado)", formatted(completedBytes))
            SettingsMessage("O aplicativo não mede os backups fora do local escolhido para exportação.")
        } else {
            SettingsSectionLabel("Ícones dos sites")
            SettingsMessage("Remove apenas os ícones guardados neste aparelho. Favoritos, sessões e downloads são preservados.")
            OutlinedButton(onClick = { confirm = true }, enabled = !cleaning) { Text("Limpar ícones locais") }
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
private fun StorageLine(label: String, value: String) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = { Text(value) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
    )
    HorizontalDivider()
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
            ListItem(
                headlineContent = { Text(item.label) },
                supportingContent = { Text(item.effect) },
                trailingContent = { Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.primary) },
                modifier = Modifier.clickable(enabled = !clearing, role = Role.Button) {
                    feedback = null
                    siteInput = ""
                    if (item == BrowserDataControl.CACHE) {
                        confirmation = BrowserPrivacyConfirmation(item, profileId = null, profileLabel = null)
                    } else {
                        val profile = profileRepository.selectedProfileOrNull()
                        confirmation = BrowserPrivacyConfirmation(item, profile?.id, profile?.label)
                    }
                },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
            )
            HorizontalDivider()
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
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (isDomain) {
                        OutlinedTextField(
                            value = siteInput, onValueChange = { siteInput = it.take(2048) },
                            label = { Text("Domínio ou endereço do site") },
                            placeholder = { Text("exemplo.com") },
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
                    } catch (unsupported: BrowserDataUnsupportedException) {
                        failed = true
                        feedback = unsupported.message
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

@Composable
private fun AboutSettings(onBack: () -> Unit) {
    val uri = LocalUriHandler.current
    var failure by remember { mutableStateOf<String?>(null) }
    fun open(url: String) {
        failure = runCatching { uri.openUri(url) }.exceptionOrNull()?.let { "Não foi possível abrir o link." }
    }
    var showPrivacy by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showPrivacy) { showPrivacy = false }
    SettingsPageLayout(if (showPrivacy) "Privacidade e tratamento de dados" else "Sobre",
        onBack = { if (showPrivacy) showPrivacy = false else onBack() }) {
        if (!showPrivacy) {
        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("ReiVex", style = MaterialTheme.typography.headlineMedium)
            Text("Versão ${BuildConfig.VERSION_NAME} · Compilação ${BuildConfig.VERSION_CODE}",
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        SettingsMessage("Código ReiVex sob Apache-2.0. Componentes de terceiros têm suas próprias licenças.")
        SettingsFlatRow(Icons.Filled.Info, "Licenças e créditos") { open("https://github.com/reinansantos9090-debug/ReiVex/blob/main/NOTICE") }
        SettingsFlatRow(Icons.Filled.Build, "Repositório oficial") { open("https://github.com/reinansantos9090-debug/ReiVex") }
        SettingsFlatRow(Icons.Filled.Archive, "Versões oficiais") { open("https://github.com/reinansantos9090-debug/ReiVex/releases") }
        SettingsFlatRow(Icons.Filled.Shield, "Privacidade e tratamento de dados") { showPrivacy = true }
        failure?.let { SettingsMessage(it, error = true) }
        } else {
        SettingsSectionLabel("Como o ReiVex trata os dados")
        SettingsMessage("A fila, o histórico e as preferências ficam neste aparelho. O ReiVex não tem conta própria ou sincronização automática.")
        SettingsMessage("O navegador envia as requisições aos sites que você abre. A sessão privada, quando compatível, não entra no histórico comum e não torna você anônimo.")
        SettingsMessage("Checar link só consulta o servidor após sua ação, sem reutilizar a sessão do navegador. A verificação de arquivos funciona localmente.")
        SettingsMessage("Feeds consultam apenas as fontes que você cadastrar. Uma pesquisa de torrents envia o termo apenas ao provedor informado; a chave não é salva.")
        SettingsMessage("Backups de favoritos e presets de transferência não incluem senhas, cookies ou histórico privado. Escolha com cuidado onde guardar o arquivo.")
        }
    }
}
