package com.reivex.browser.settings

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
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.reivex.browser.downloads.DownloadAdvancedScreen
import com.reivex.browser.downloads.DownloadSettingsPage
import com.reivex.browser.downloads.DownloadSettingsScreen
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.SmartDownloadClipboard
import com.reivex.browser.downloads.DownloadPresentationSettingsScreen
import com.reivex.browser.ui.components.ReiVexPageTransition
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class SettingsPage(val downloads: DownloadSettingsPage? = null) {
    OVERVIEW,
    TRANSFERS(DownloadSettingsPage.TRANSFERS),
    NETWORK(DownloadSettingsPage.NETWORK),
    DESTINATION(DownloadSettingsPage.DESTINATION),
    LINK_PROFILE(DownloadSettingsPage.LINK_PROFILE),
    BROWSER(DownloadSettingsPage.BROWSER),
    BROWSER_APPEARANCE(DownloadSettingsPage.BROWSER_APPEARANCE),
    STORAGE, PRIVACY, ABOUT, SMART_DOWNLOAD, ADVANCED, TRANSFER_BACKUP, TRANSFER_STATS, FEEDS, SEARCH_TORRENTS,
    APP_APPEARANCE, DOWNLOAD_PRESENTATION, QUICK_TILES, BROWSER_PROFILES,
}

@Composable
internal fun PlatformSettingsScreen(
    onBack: () -> Unit,
    onActivity: () -> Unit,
    onBackup: () -> Unit,
    onSmartDownloadChange: () -> Unit = {},
) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.OVERVIEW) }
    val overviewScroll = rememberScrollState()
    var settingsQuery by rememberSaveable { mutableStateOf("") }
    fun back() { if (page == SettingsPage.OVERVIEW) onBack() else page = SettingsPage.OVERVIEW }
    BackHandler(enabled = page != SettingsPage.OVERVIEW) { back() }
    ReiVexPageTransition(page, label = "Páginas de configurações", modifier = Modifier.fillMaxSize()) { destination ->
        when (destination) {
            SettingsPage.SMART_DOWNLOAD -> SmartDownloadSettings(::back, onSmartDownloadChange)
            SettingsPage.STORAGE -> StorageSettings(::back)
            SettingsPage.FEEDS -> {
                val context = LocalContext.current
                FeedsScreen(::back) { title, url, _ ->
                    val target = if (url.startsWith("magnet:", ignoreCase = true))
                        Intent(Intent.ACTION_VIEW, Uri.parse(url), context, TorrentActivity::class.java)
                    else Intent(context, DownloadsActivity::class.java)
                        .putExtra("downloadUrl", url)
                        .putExtra(Intent.EXTRA_TITLE, title.take(180))
                    context.startActivity(target)
                }
            }
            SettingsPage.SEARCH_TORRENTS -> {
                val context = LocalContext.current
                TorrentSearchScreen(::back) { magnet ->
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(magnet), context, TorrentActivity::class.java))
                }
            }
            SettingsPage.TRANSFER_STATS -> TransferLocalStatsScreen(::back)
            SettingsPage.TRANSFER_BACKUP -> TransferPreferencesBackupScreen(::back)
            SettingsPage.APP_APPEARANCE -> AppAppearanceSettings(::back)
            SettingsPage.DOWNLOAD_PRESENTATION -> DownloadPresentationSettingsScreen(::back)
            SettingsPage.QUICK_TILES -> QuickSettingsTileSettings(::back)
            SettingsPage.ADVANCED -> DownloadAdvancedScreen(::back) { page = SettingsPage.BROWSER }
            SettingsPage.PRIVACY -> BrowserPrivacySettings(::back)
            SettingsPage.ABOUT -> AboutSettings(::back)
            SettingsPage.OVERVIEW -> {
                val context = LocalContext.current
                var failure by rememberSaveable { mutableStateOf<String?>(null) }
                fun openBrowserProfiles() {
                    context.startActivity(Intent(context, DownloadBrowserActivity::class.java)
                        .putExtra(DownloadBrowserActivity.EXTRA_OPEN_PROFILE_SETTINGS, true))
                }
                fun openTorrentPreferences() {
                    context.startActivity(Intent(context, TorrentActivity::class.java).putExtra(TorrentActivity.EXTRA_SETTINGS, true))
                }
                SettingsPageLayout("Configurações", onBack, scroll = overviewScroll) {
                    OutlinedTextField(
                        value = settingsQuery,
                        onValueChange = { settingsQuery = it.take(120) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Buscar nas configurações") },
                        singleLine = true,
                        trailingIcon = if (settingsQuery.isEmpty()) null else ({
                            TextButton(onClick = { settingsQuery = "" }) { Text("Limpar") }
                        }),
                    )
                    if (settingsQuery.isNotBlank()) {
                        val static = listOf(
                            Triple(SettingsPage.SMART_DOWNLOAD, "Download inteligente", "Área de transferência, notificação e links copiados"),
                            Triple(SettingsPage.ADVANCED, "Configurações avançadas", "Legendas, OkHttp, agendamento, filtros e energia"),
                            Triple(SettingsPage.SEARCH_TORRENTS, "Buscar torrents", "Provedor personalizado, Torznab, Jackett, Prowlarr, magnet"),
                            Triple(SettingsPage.FEEDS, "Feeds RSS e Atom", "Fontes, filtros de anexos e atualização periódica"),
                            Triple(SettingsPage.TRANSFER_STATS, "Estatísticas dos downloads", "Volume local, conclusões e períodos"),
                            Triple(SettingsPage.TRANSFER_BACKUP, "Backup da transferência", "Exportar, importar, conexões e limites"),
                            Triple(SettingsPage.APP_APPEARANCE, "Aparência do app", "Tema e animações do ReiVex"),
                            Triple(SettingsPage.DOWNLOAD_PRESENTATION, "Exibição dos downloads", "Filtros, velocidade, progresso e organização da lista"),
                            Triple(SettingsPage.QUICK_TILES, "Blocos de acesso rápido", "Atalhos para o painel do Android"),
                            Triple(SettingsPage.BROWSER_PROFILES, "Perfis do navegador", "Espaços, sessões, cookies e histórico separados"),
                            Triple(SettingsPage.PRIVACY, "Privacidade do navegador", "Cookies, dados de sites, cache e histórico"),
                            Triple(SettingsPage.STORAGE, "Armazenamento", "Espaço e pasta de downloads"),
                            Triple(SettingsPage.ABOUT, "Sobre o ReiVex", "Versão, licenças e créditos"),
                        )
                        val matches = (static + SettingsPage.entries.mapNotNull { target ->
                            target.downloads?.let {
                                val extra = when (target) {
                                    SettingsPage.TRANSFERS -> "conexões partes buffer novas tentativas"
                                    SettingsPage.NETWORK -> "wifi vpn bateria carregamento velocidade"
                                    else -> ""
                                }
                                Triple(target, it.title, "${it.summary} $extra".trim())
                            }
                        }).filter { settingsLookupMatches(settingsQuery,"${it.second} ${it.third}") }
                        val torrentsMatch = settingsLookupMatches(settingsQuery, "torrents torrent magnet tracker rastreador conexões semeadura")
                        if (matches.isEmpty() && !torrentsMatch) SettingsMessage("Nenhuma configuração encontrada.")
                        matches.forEach { (target, title, description) ->
                            SettingsRow(Icons.Filled.Tune, title, description) {
                                settingsQuery = ""
                                if (target == SettingsPage.BROWSER_PROFILES) openBrowserProfiles() else page = target
                            }
                        }
                        if (torrentsMatch) SettingsRow(Icons.Filled.Download, "Torrents", "Conexões, rastreadores e semeadura.") {
                            settingsQuery = ""
                            openTorrentPreferences()
                        }
                    } else {
                    fun downloadRowTitle(destination: SettingsPage) = requireNotNull(destination.downloads).title
                    fun downloadRowSummary(destination: SettingsPage) = requireNotNull(destination.downloads).summary
                    VexSectionLabel("Downloads")
                    SettingsRow(Icons.Filled.Download, "Torrents", "Limites de transferência e descoberta de pares.") {
                        openTorrentPreferences()
                    }
                    SettingsRow(Icons.Filled.Download, downloadRowTitle(SettingsPage.TRANSFERS), downloadRowSummary(SettingsPage.TRANSFERS)) {
                        page = SettingsPage.TRANSFERS
                    }
                    SettingsRow(Icons.Filled.Wifi, downloadRowTitle(SettingsPage.NETWORK), downloadRowSummary(SettingsPage.NETWORK)) {
                        page = SettingsPage.NETWORK
                    }
                    SettingsRow(Icons.Filled.FolderOpen, downloadRowTitle(SettingsPage.DESTINATION), downloadRowSummary(SettingsPage.DESTINATION)) {
                        page = SettingsPage.DESTINATION
                    }
                    SettingsRow(Icons.Filled.Key, downloadRowTitle(SettingsPage.LINK_PROFILE), downloadRowSummary(SettingsPage.LINK_PROFILE)) {
                        page = SettingsPage.LINK_PROFILE
                    }
                    SettingsRow(Icons.Filled.Download, "Download inteligente", "Detecte URLs copiadas, escolha filtros e configure as notificações.") {
                        page = SettingsPage.SMART_DOWNLOAD
                    }
                    SettingsRow(Icons.Filled.Tune, "Configurações avançadas", "Energia, mídia, rede, arquivos e entrada de links.") {
                        page = SettingsPage.ADVANCED
                    }
                    SettingsRow(Icons.Filled.Download, "Buscar torrents", "Consulte um provedor Torznab que você indicar.") {
                        page = SettingsPage.SEARCH_TORRENTS
                    }
                    SettingsRow(Icons.Filled.Download, "Feeds RSS e Atom", "Adicione fontes e revise seus novos anexos.") {
                        page = SettingsPage.FEEDS
                    }
                    SettingsRow(Icons.Filled.History, "Estatísticas dos downloads", "Veja volume registrado e conclusões por período.") {
                        page = SettingsPage.TRANSFER_STATS
                    }
                    SettingsRow(Icons.Filled.Archive, "Backup da transferência", "Exporte ou restaure conexões, partes, limites e tentativas.") {
                        page = SettingsPage.TRANSFER_BACKUP
                    }
                    SettingsRow(Icons.Filled.Tune, "Exibição dos downloads", "Filtros, velocidade, progresso e organização da lista.") {
                        page = SettingsPage.DOWNLOAD_PRESENTATION
                    }
                    VexSectionLabel("Navegador", modifier = Modifier.padding(top = 16.dp))
                    SettingsRow(Icons.Filled.Language, "Perfis do navegador", "Separe sessões, histórico e preferências.", ::openBrowserProfiles)
                    SettingsRow(Icons.Filled.Language, downloadRowTitle(SettingsPage.BROWSER_APPEARANCE), downloadRowSummary(SettingsPage.BROWSER_APPEARANCE)) {
                        page = SettingsPage.BROWSER_APPEARANCE
                    }
                    SettingsRow(Icons.Filled.Shield, downloadRowTitle(SettingsPage.BROWSER), downloadRowSummary(SettingsPage.BROWSER)) {
                        page = SettingsPage.BROWSER
                    }
                    SettingsRow(Icons.Filled.Security, "Privacidade do navegador", "Gerencie cookies, cache e dados armazenados pelos sites.") {
                        page = SettingsPage.PRIVACY
                    }
                    SettingsRow(Icons.Filled.Archive, "Backup de favoritos", "Guarde e restaure os sites favoritos do navegador.", onBackup)
                    VexSectionLabel("Aplicativo", modifier = Modifier.padding(top = 16.dp))
                    SettingsRow(Icons.Filled.Tune, "Aparência do app", "Tema e animações do ReiVex.") {
                        page = SettingsPage.APP_APPEARANCE
                    }
                    SettingsRow(Icons.Filled.Tune, "Blocos de acesso rápido", "Escolha até quatro atalhos para o painel do Android.") {
                        page = SettingsPage.QUICK_TILES
                    }
                    SettingsRow(Icons.Filled.History, "Atividades", "Revise os eventos registrados e as preferências do histórico.", onActivity)
                    SettingsRow(Icons.Filled.Notifications, "Notificações", "Controle as categorias nos ajustes do Android.") {
                        val uri = Uri.parse("package:${context.packageName}")
                        val intent = if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
                        failure = runCatching { context.startActivity(intent) }.exceptionOrNull()
                            ?.let { "Não foi possível abrir as configurações do Android." }
                    }
                    failure?.let { SettingsMessage(it, error = true) }
                    SettingsRow(Icons.Filled.Storage, "Armazenamento", "Confira o espaço usado pelo ReiVex e pelos downloads.") {
                        page = SettingsPage.STORAGE
                    }
                    SettingsRow(Icons.Filled.Info, "Sobre o ReiVex", "Versão, licenças, créditos e uso de dados.") {
                        page = SettingsPage.ABOUT
                    }
                    }
                }
            }
            else -> DownloadSettingsScreen(page = requireNotNull(destination.downloads), onBack = ::back)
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
        SmartSwitch("Sugerir qualquer link HTTP ou HTTPS", "Inclui URLs sem extensão e páginas; desligado, sugere só arquivos reconhecidos.", all, enabled) {
            all = it
            smart.setAllLinks(it)
            onChange()
        }
        OutlinedTextField(
            value = excluded,
            onValueChange = {
                excluded = it.take(256)
                smart.setExcludedExtensions(excluded)
            },
            enabled = enabled,
            label = { Text("Extensões ignoradas") },
            supportingText = { Text("Exemplo: jpg, png, apk") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
        )
        VexSectionLabel("Ao tocar numa sugestão", modifier = Modifier.padding(top = 12.dp))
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
        SmartSwitch("Renomear arquivos de tamanhos diferentes", "Sugere um nome numerado nos downloads novos quando o tamanho exato difere de um arquivo salvo com o mesmo nome.", renameDistinct) {
            renameDistinct = it; smart.setRenameDistinct(it)
        }
        SmartSwitch("Silenciar avisos extras da fila", "Oculta avisos extras de inclusão e falha. Mantém os registros, as conclusões e o progresso exigido pelo Android.", quiet) {
            quiet = it; smart.setQuietStatus(it)
        }
        SmartSwitch("Vibrar ao detectar link", "Usa o retorno tátil do Android quando aparece uma sugestão no ReiVex.", vibrate, enabled) {
            vibrate = it; smart.setVibration(it)
        }
        if (Build.VERSION.SDK_INT >= 29) SettingsMessage(
            "No Android 10 ou mais novo, o ReiVex só pode ler a área de transferência com a janela em foco. Enquanto estiver em outro app, toque no atalho da notificação ou use Compartilhar → ReiVex."
        )
    }
}

@Composable
private fun SmartSwitch(title: String, description: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        trailingContent = {
            Switch(checked = checked, onCheckedChange = onChange, enabled = enabled,
                modifier = Modifier.semantics { contentDescription = title })
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
    )
    HorizontalDivider()
}

@Composable
private fun SettingsPageLayout(
    title: String,
    onBack: () -> Unit,
    scroll: androidx.compose.foundation.ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        VexScreenHeader(title = title, onBack = onBack)
        Column(
            Modifier.widthIn(max = 760.dp).fillMaxWidth().verticalScroll(scroll)
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
}

@Composable
private fun SettingsRow(icon: ImageVector, title: String, description: String, action: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        leadingContent = { Icon(icon, null) },
        trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
        modifier = Modifier.clickable(role = Role.Button, onClick = action),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
    )
    HorizontalDivider()
}

@Composable
private fun SettingsMessage(message: String, error: Boolean = false) {
    Text(
        message,
        modifier = Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private data class StorageDetails(val favicons: Long, val databases: Long, val platform: PlatformStorageUsage?)

@Composable
private fun StorageSettings(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val faviconDir = remember(context) { File(context.filesDir, "browser-favicons") }
    val rows by DownloadSnapshots.items.collectAsStateWithLifecycle()
    val completedBytes = remember(rows) {
        rows.asSequence().filter { it.state == "COMPLETE" }.sumOf { it.bytes.coerceIn(0, 4_398_046_511_104L) }
    }
    val scope = rememberCoroutineScope()
    var details by remember { mutableStateOf<StorageDetails?>(null) }
    var loading by remember { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var cleaning by remember { mutableStateOf(false) }
    var measurementFailed by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(context, refresh) {
        loading = true
        measurementFailed = false
        try {
            details = withContext(Dispatchers.IO) {
                DownloadSnapshots.refresh(context)
                val icons = faviconDir.listFiles().orEmpty().filter { it.isFile && it.extension == "png" }.sumOf { it.length() }
                val db = context.databaseList().sumOf { context.getDatabasePath(it).length() }
                StorageDetails(icons, db, readOwnStorageUsage(context))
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

    SettingsPageLayout("Armazenamento", onBack) {
        VexSectionLabel("Espaço do ReiVex")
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
            StorageLine("Arquivos dos bancos locais", formatted(it.databases))
            StorageLine("Ícones locais do navegador", formatted(it.favicons))
        }
        TextButton(onClick = { refresh++ }, enabled = !loading && !cleaning) { Text("Atualizar medição") }

        VexSectionLabel("Downloads e backups", modifier = Modifier.padding(top = 12.dp))
        StorageLine("Downloads concluídos (tamanho registrado)", formatted(completedBytes))
        SettingsMessage("O aplicativo não mede os backups fora do local escolhido para exportação.")
        VexSectionLabel("Limpeza", modifier = Modifier.padding(top = 12.dp))
        OutlinedButton(onClick = { confirm = true }, enabled = !cleaning) { Text("Limpar ícones locais") }
        feedback?.let { SettingsMessage(it) }
    }

    if (confirm) AlertDialog(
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

@Composable
private fun BrowserPrivacySettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var control by rememberSaveable { mutableStateOf<BrowserDataControl?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }

    SettingsPageLayout("Privacidade do navegador", onBack) {
        VexSectionLabel("Limpeza seletiva", "Escolha quais dados do navegador normal deseja remover.")
        BrowserDataControl.entries.forEach { item ->
            ListItem(
                headlineContent = { Text(item.label) },
                supportingContent = { Text(item.effect) },
                trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                modifier = Modifier.clickable(enabled = !clearing, role = Role.Button) { control = item },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
            )
            HorizontalDivider()
        }
        feedback?.let { SettingsMessage(it, error = failed) }
    }

    control?.let { selected ->
        AlertDialog(
            onDismissRequest = { if (!clearing) control = null },
            title = { Text("Limpar: ${selected.label}?") },
            text = { Text(selected.effect + " Arquivos baixados e favoritos não serão apagados.") },
            confirmButton = { TextButton(enabled = !clearing, onClick = {
                clearing = true
                feedback = null
                failed = false
                scope.launch {
                    try {
                        feedback = clearBrowserData(context, selected)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                        feedback = "Não foi possível limpar esses dados neste aparelho."
                    } finally {
                        clearing = false
                        control = null
                    }
                }
            }) { Text("Confirmar limpeza") } },
            dismissButton = { TextButton(enabled = !clearing, onClick = { control = null }) { Text("Cancelar") } },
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
    SettingsPageLayout("Sobre o ReiVex", onBack) {
        VexSectionLabel("ReiVex", "Versão ${BuildConfig.VERSION_NAME} · Compilação ${BuildConfig.VERSION_CODE}")
        SettingsMessage("Código ReiVex sob Apache-2.0. Componentes de terceiros têm suas próprias licenças.")
        TextButton(onClick = { open("https://github.com/reinansantos9090-debug/ReiVex/blob/main/NOTICE") }) { Text("Licenças e créditos") }
        TextButton(onClick = { open("https://github.com/reinansantos9090-debug/ReiVex") }) { Text("Repositório oficial") }
        TextButton(onClick = { open("https://github.com/reinansantos9090-debug/ReiVex/releases") }) { Text("Versões oficiais") }
        failure?.let { SettingsMessage(it, error = true) }
        VexSectionLabel("Como o ReiVex trata os dados", modifier = Modifier.padding(top = 12.dp))
        SettingsMessage("A fila, o histórico e as preferências ficam neste aparelho. O ReiVex não tem conta própria ou sincronização automática.")
        SettingsMessage("O navegador envia as requisições aos sites que você abre. A sessão privada, quando compatível, não entra no histórico comum e não torna você anônimo.")
        SettingsMessage("Checar link só consulta o servidor após sua ação, sem reutilizar a sessão do navegador. A verificação de arquivos funciona localmente.")
        SettingsMessage("Feeds consultam apenas as fontes que você cadastrar. Uma pesquisa de torrents envia o termo apenas ao provedor informado; a chave não é salva.")
        SettingsMessage("Backups de favoritos e presets de transferência não incluem senhas, cookies ou histórico privado. Escolha com cuidado onde guardar o arquivo.")
    }
}
