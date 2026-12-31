package com.reivex.browser.torrent

import com.reivex.browser.settings.SettingsActionRow
import com.reivex.browser.ui.components.VexAlertDialog
import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.reivex.browser.downloads.persistDownloadTree
import com.reivex.browser.settings.SettingsSectionLabel
import com.reivex.browser.settings.SettingsRadioRow
import com.reivex.browser.settings.SettingsToggleRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SortByAlpha
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Percent
import androidx.compose.material.icons.rounded.Outbox
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LastPage
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Input
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FirstPage
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DeviceHub
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.AltRoute
import androidx.compose.material.icons.rounded.AddToQueue
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
internal fun TorrentSettings(queue: TorrentQueue) {
    var options by remember { mutableStateOf(queue.readOptions()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<TorrentEdit?>(null) }
    var chooseEncryption by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<TorrentConfirmation?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val peerBlocklist = remember(context.applicationContext) { TorrentIpBlocklistStore(context) }
    var blocklistCount by remember { mutableStateOf<Int?>(null) }
    var blocklistUnreadable by remember { mutableStateOf(false) }
    var blocklistBusy by remember { mutableStateOf(true) }
    var blocklistPreview by remember { mutableStateOf<TorrentIpBlocklist.Review?>(null) }
    var blocklistRemove by remember { mutableStateOf(false) }
    var blocklistNotice by remember { mutableStateOf<String?>(null) }
    var advancedExpanded by remember { mutableStateOf(false) }

    LaunchedEffect(peerBlocklist) {
        try { blocklistCount = withContext(Dispatchers.IO) { peerBlocklist.read().size } }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: IOException) { blocklistUnreadable = true }
        finally { blocklistBusy = false }
    }

    val blocklistPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data.takeIf { result.resultCode == Activity.RESULT_OK }
        if (uri != null && !blocklistBusy) scope.launch {
            blocklistBusy = true
            blocklistNotice = null
            try {
                blocklistPreview = withContext(Dispatchers.IO) {
                    if (uri.scheme != "content") throw IOException()
                    val active = coroutineContext
                    val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
                    input.use { TorrentIpBlocklist.readDocument(it, active::ensureActive) }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (invalid: TorrentIpBlocklist.Invalid) { blocklistNotice = invalid.message }
            catch (_: Exception) { blocklistNotice = "Não foi possível ler a lista selecionada. A lista anterior não mudou." }
            finally { blocklistBusy = false }
        }
    }

    fun saveBlocklist(preview: TorrentIpBlocklist.Review?) {
        if (blocklistBusy) return
        blocklistPreview = null
        blocklistRemove = false
        blocklistBusy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (preview == null) peerBlocklist.remove() else peerBlocklist.replace(preview)
                }
                blocklistCount = preview?.rules?.size ?: 0
                blocklistUnreadable = false
                blocklistNotice = if (preview == null) "Lista removida para a próxima sessão."
                    else "Lista salva para a próxima sessão."
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { blocklistNotice = "Não foi possível salvar a alteração da lista." }
            finally { blocklistBusy = false }
        }
    }

    fun save(change: (TorrentOptions) -> TorrentOptions) {
        val old = options
        val next = TorrentOptions.decode(change(old).encode(), old)
        queue.saveOptions(next)
        options = next
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { queue.applyAvailability(old, next) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Não foi possível atualizar a fila. Abra as configurações novamente." }
        }
    }
    val outputPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) { persistDownloadTree(context, uri) }
                save { it.copy(outputTree = uri.toString()) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Escolha uma pasta gravável para os arquivos." }
        }
    }
    val watchPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    try {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    } catch (_: SecurityException) {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    check(DocumentFile.fromTreeUri(context, uri)?.isDirectory == true)
                }
                save { it.copy(watchTree = uri.toString(), removeImported = false) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "O ReiVex não conseguiu manter acesso à pasta de monitoramento." }
        }
    }
    val watchWritable by produceState(false, options.watchTree) {
        value = withContext(Dispatchers.IO) {
            context.contentResolver.persistedUriPermissions.any {
                it.uri.toString() == options.watchTree && it.isWritePermission
            }
        }
    }

    fun number(title: String, value: Int, range: IntRange, change: (TorrentOptions, Int) -> TorrentOptions) {
        dialog = TorrentEdit(title, value.toString(), "De ${range.first} a ${range.last}.", numeric = true) { input ->
            val n = input.trim().toIntOrNull()?.takeIf { it in range } ?: return@TorrentEdit false
            save { change(it, n) }
            true
        }
    }
    fun confirm(title: String, detail: String, change: (TorrentOptions) -> TorrentOptions) {
        confirmation = TorrentConfirmation(title, detail) { save(change) }
    }
    fun limitText(value: Int, unit: String, off: String = "Desativado") =
        if (value == 0) off else "$value $unit"

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            SettingsSectionLabel("Downloads", "Rede e carregamento continuam seguindo as preferências gerais.")
            error?.let { Text(it, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error) }
            TorrentSwitch(Icons.Rounded.Hub, "Ativar torrents", "Permite usar o módulo e a rede BitTorrent.", options.enabled) {
                save { old -> old.copy(enabled = it) }
            }
            TorrentSwitch(Icons.Rounded.Download, "Baixar torrents", "Controla novos downloads e itens na fila.", options.downloading, options.enabled) {
                save { old -> old.copy(downloading = it) }
            }
            TorrentSwitch(Icons.Rounded.SortByAlpha, "Baixar em sequência", "Usada em novos downloads e ao retomar. A reprodução progressiva ainda pode antecipar trechos necessários.",
                options.sequentialDownload, options.enabled) { on -> save { it.copy(sequentialDownload = on) } }
            TorrentSettingRow(Icons.Rounded.Radar, "Rastreadores padrão", if (options.defaultTrackers.isEmpty()) "Desativado" else
                "${options.defaultTrackers.size} rastreador(es). Nunca são adicionados a torrents privados.", options.enabled) {
                dialog = TorrentEdit("Rastreadores padrão", options.defaultTrackers.joinToString("\n"),
                    "Até 20 URLs HTTP, HTTPS ou UDP, uma por linha. Deixe vazio para desativar.") { raw ->
                    val trackers = defaultTorrentTrackers(raw) ?: return@TorrentEdit false
                    save { it.copy(defaultTrackers = trackers) }
                    true
                }
            }
            TorrentSettingRow(Icons.Rounded.DownloadForOffline, "Limite de download", limitText(options.maxDownloadKiB, "KiB/s", "Sem limite"), options.enabled) {
                number("Limite de download (KiB/s; 0 = sem limite)", options.maxDownloadKiB, 0..65536) { old, n ->
                    old.copy(maxDownloadKiB = n)
                }
            }
            TorrentSettingRow(Icons.Rounded.Upload, "Limite de envio durante o download", "${options.maxUploadKiB} KiB/s", options.enabled) {
                number("Envio durante download (KiB/s)", options.maxUploadKiB, 16..4096) { old, n -> old.copy(maxUploadKiB = n) }
            }
        }
        item {
            TorrentGroup("Semeadura")
            TorrentSwitch(Icons.Rounded.Share, "Semear torrents", "Continua enviando dados após concluir.", options.seeding, options.enabled) { on ->
                if (!on) save { it.copy(seeding = false) }
                else confirm("Ativar semeadura?", "O aparelho poderá enviar arquivos concluídos aos pares e consumir dados.") {
                    it.copy(seeding = true)
                }
            }
            val enabled = options.enabled && options.seeding
            TorrentSettingRow(Icons.Rounded.Groups, "Semeaduras simultâneas", options.simultaneousSeeds.toString(), enabled) {
                number("Semeaduras simultâneas", options.simultaneousSeeds, 1..16) { old, n -> old.copy(simultaneousSeeds = n) }
            }
            TorrentSettingRow(Icons.Rounded.CloudUpload, "Velocidade de upload", limitText(options.seedUploadKiB, "KiB/s", "Sem limite"), enabled) {
                number("Envio das sementes (KiB/s; 0 = sem limite)", options.seedUploadKiB, 0..65536) { old, n ->
                    old.copy(seedUploadKiB = n)
                }
            }
            TorrentSettingRow(Icons.Rounded.Percent, "Limitar proporção de compartilhamento", limitText(options.seedRatioPercent, "%"), enabled) {
                number("Proporção em % (100% = 1:1; 0 = desativado)", options.seedRatioPercent, 0..10000) { old, n ->
                    old.copy(seedRatioPercent = n)
                }
            }
            TorrentSettingRow(Icons.Rounded.Timer, "Limitar tempo de semeadura", limitText(options.seedMinutes, "min"), enabled) {
                number("Tempo em minutos (0 = desativado)", options.seedMinutes, 0..10080) { old, n -> old.copy(seedMinutes = n) }
            }
        }
        item {
            TorrentGroup("Armazenamento")
            TorrentSwitch(Icons.Rounded.Tune, "Configurações individuais", "Use preferências de pasta e organização próprias para torrents.",
                options.separateStorage, options.enabled) { on -> save { it.copy(separateStorage = on) } }
            val enabled = options.enabled && options.separateStorage
            TorrentSwitch(Icons.Rounded.CreateNewFolder, "Catalogar", "Cria uma pasta separada para cada torrent salvo.", options.catalog, enabled) { on ->
                save { it.copy(catalog = on) }
            }
            TorrentSettingRow(Icons.Rounded.FolderOpen, "Pasta para os arquivos", torrentFolderLabel(options.outputTree, "Escolher ao salvar"), enabled) {
                runCatching { outputPicker.launch(null) }.onFailure { error = "Seletor de pasta indisponível." }
            }
            if (enabled && options.outputTree != null) TextButton(
                onClick = { save { it.copy(outputTree = null) } }, modifier = Modifier.padding(horizontal = 12.dp),
            ) { Text("Escolher a pasta ao salvar") }
        }
        item {
            TorrentSettingRow(Icons.Rounded.Tune, "Avançado",
                if (advancedExpanded) "Ocultar monitoramento, conexões, descoberta, bloqueio de IP, criptografia e portas."
                else "Monitoramento, conexões, descoberta, bloqueio de IP, criptografia e portas.",
                true) { advancedExpanded = !advancedExpanded }
        }
        if (advancedExpanded) {
        item {
            TorrentGroup("Monitoramento")
            TorrentSwitch(Icons.Rounded.AddToQueue, "Adicionar torrents automaticamente", "Importa arquivos .torrent da pasta autorizada.",
                options.autoAdd, options.enabled) { on ->
                if (!on) save { it.copy(autoAdd = false) }
                else confirm("Adicionar automaticamente?", "Arquivos válidos da pasta selecionada entram na fila sem outra confirmação.") {
                    it.copy(autoAdd = true)
                }
            }
            TorrentSwitch(Icons.Rounded.DeleteSweep, "Remover torrents adicionados", "Apaga apenas o .torrent original depois de importado e agendado.",
                options.removeImported, options.enabled && options.autoAdd && watchWritable) { on ->
                if (!on) save { it.copy(removeImported = false) }
                else confirm("Remover descritores importados?", "O arquivo .torrent original será excluído da pasta monitorada. Arquivos baixados não são apagados.") {
                    it.copy(removeImported = true)
                }
            }
            TorrentSettingRow(Icons.Rounded.FindInPage, "Diretório de monitoramento", torrentFolderLabel(options.watchTree, "Escolher pasta"),
                options.enabled && options.autoAdd) {
                runCatching { watchPicker.launch(null) }.onFailure { error = "Seletor de pasta indisponível." }
            }
            Text("O Android faz a busca periodicamente, a partir de 15 minutos, e pode atrasá-la em segundo plano.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        item {
            TorrentGroup("Limites de conexões")
            TorrentSettingRow(Icons.Rounded.Lan, "Número de conexões", options.globalConnections.toString(), options.enabled) {
                number("Conexões no total", options.globalConnections, 10..1000) { old, n -> old.copy(globalConnections = n) }
            }
            TorrentSettingRow(Icons.Rounded.FormatListNumbered, "Número de conexões por torrent", options.perTorrentConnections.toString(), options.enabled) {
                number("Conexões por torrent", options.perTorrentConnections, 2..500) { old, n -> old.copy(perTorrentConnections = n) }
            }
            TorrentSettingRow(Icons.Rounded.Outbox, "Slots de upload por torrent", options.uploadSlots.toString(), options.enabled) {
                number("Slots de upload", options.uploadSlots, 1..50) { old, n -> old.copy(uploadSlots = n) }
            }
        }
        item {
            TorrentGroup("Descoberta e transporte")
            TorrentSwitch(Icons.Rounded.DeviceHub, "Usar DHT", "Descobre pares sem um rastreador.", options.dht, options.enabled) { on -> save { it.copy(dht = on) } }
            TorrentSwitch(Icons.Rounded.WifiFind, "Usar LSD", "Descobre pares na rede local. Inativo no modo anônimo.", options.lsd,
                options.enabled && !options.anonymous) { on -> save { it.copy(lsd = on) } }
            TorrentSwitch(Icons.Rounded.Speed, "Usar uTP", "Permite conexões BitTorrent por UDP.", options.utp, options.enabled) { on -> save { it.copy(utp = on) } }
            TorrentSwitch(Icons.Rounded.Router, "Usar UPnP", "Solicita encaminhamento de porta no roteador.", options.upnp,
                options.enabled && options.incoming && !options.anonymous) { on -> save { it.copy(upnp = on) } }
            TorrentSwitch(Icons.Rounded.AltRoute, "Usar NAT-PMP", "Alternativa para mapear a porta no roteador.", options.natPmp,
                options.enabled && options.incoming && !options.anonymous) { on -> save { it.copy(natPmp = on) } }
            TorrentSwitch(Icons.Rounded.Input, "Aceitar conexões de entrada", "Permite que pares iniciem conexões TCP/uTP.", options.incoming, options.enabled) { on ->
                save { it.copy(incoming = on) }
            }
            TorrentSwitch(Icons.Rounded.VisibilityOff, "Modo anônimo", "Reduz identificadores do cliente. Não oculta seu IP dos pares.", options.anonymous, options.enabled) { on ->
                save { it.copy(anonymous = on) }
            }
        }
        item {
            TorrentGroup("Bloqueio de IP de pares")
            val status = when {
                blocklistBusy -> "Verificando lista…"
                blocklistUnreadable -> "Lista ilegível. Substitua ou remova para abrir novas sessões."
                (blocklistCount ?: 0) > 0 -> "$blocklistCount faixa(s) de IP salvas."
                else -> "Nenhuma lista salva."
            }
            TorrentSettingRow(Icons.Rounded.Block, "Importar lista de IPs", status, !blocklistBusy) {
                val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/octet-stream"))
                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { blocklistPicker.launch(picker) }
                    .onFailure { blocklistNotice = "Seletor de arquivo indisponível." }
            }
            Text("Só se aplica a pares do BitTorrent em uma nova sessão, sem alterar as conexões já abertas. " +
                "Para aplicar antes de retomar, pause os downloads e interrompa temporariamente a semeadura.",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall)
            Text("Texto UTF-8 até 512 KiB, com um IP, faixa de IPs ou CIDR por linha.",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall)
            if (blocklistUnreadable || (blocklistCount ?: 0) > 0) TextButton(
                onClick = { blocklistRemove = true }, enabled = !blocklistBusy,
                modifier = Modifier.padding(horizontal = 12.dp),
            ) { Text("Remover lista salva") }
            blocklistNotice?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall) }
        }
        item {
            TorrentGroup("Criptografia")
            TorrentSettingRow(Icons.Rounded.Shield, "Modo de criptografia", options.encryption.label, options.enabled) { chooseEncryption = true }
            val enabled = options.enabled && options.encryption != TorrentEncryption.OFF
            TorrentSwitch(Icons.Rounded.Lock, "Criptografia nas conexões de entrada", "Aplica o modo à direção de entrada.", options.encryptIncoming,
                enabled && options.incoming) { on -> save { it.copy(encryptIncoming = on) } }
            TorrentSwitch(Icons.Rounded.EnhancedEncryption, "Criptografia nas conexões de saída", "Aplica o modo à direção de saída.", options.encryptOutgoing,
                enabled) { on -> save { it.copy(encryptOutgoing = on) } }
        }
        item {
            TorrentGroup("Portas")
            TorrentSwitch(Icons.Rounded.Shuffle, "Usar porta aleatória", "O sistema escolhe uma porta disponível.", options.randomPort, options.enabled) { on ->
                save { it.copy(randomPort = on) }
            }
            val enabled = options.enabled && !options.randomPort
            TorrentSettingRow(Icons.Rounded.FirstPage, "Início do alcance", options.portStart.toString(), enabled) {
                number("Primeira porta da faixa", options.portStart, 1024..65535) { old, n ->
                    old.copy(portStart = n, portEnd = old.portEnd.coerceIn(n, minOf(65535, n + 100)))
                }
            }
            TorrentSettingRow(Icons.Rounded.LastPage, "Fim do alcance", options.portEnd.toString(), enabled) {
                number("Última porta da faixa", options.portEnd, options.portStart..minOf(65535, options.portStart + 100)) { old, n ->
                    old.copy(portEnd = n)
                }
            }
        }
        }
    }
    blocklistPreview?.let { preview ->
        val warning = if (preview.coversEntireFamily) {
            "\n\nA lista bloqueará todos os pares de pelo menos uma família de endereços."
        } else ""
        VexAlertDialog(
            onDismissRequest = { blocklistPreview = null },
            title = { Text("Salvar lista para pares?") },
            text = { Text("${preview.linesWithRules} regra(s) lida(s): ${preview.ipv4Count} faixa(s) IPv4 e " +
                "${preview.ipv6Count} IPv6 após juntar sobreposições. Substitui a lista anterior na próxima sessão.$warning") },
            dismissButton = { TextButton(onClick = { blocklistPreview = null }) { Text("Cancelar") } },
            confirmButton = { TextButton(onClick = { saveBlocklist(preview) }) { Text("Salvar lista") } },
        )
    }
    if (blocklistRemove) VexAlertDialog(
        onDismissRequest = { blocklistRemove = false },
        title = { Text("Remover lista de IPs?") },
        text = { Text("A próxima sessão de torrent não usará essa lista. O arquivo selecionado não será excluído.") },
        dismissButton = { TextButton(onClick = { blocklistRemove = false }) { Text("Cancelar") } },
        confirmButton = { TextButton(onClick = { saveBlocklist(null) }) { Text("Remover lista") } },
    )
    dialog?.let { edit -> TorrentEditDialog(edit) { dialog = null } }
    confirmation?.let { pending ->
        VexAlertDialog(onDismissRequest = { confirmation = null }, title = { Text(pending.title) },
            text = { Text(pending.detail) },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancelar") } },
            confirmButton = { TextButton(onClick = { confirmation = null; pending.onConfirm() }) { Text("Ativar") } })
    }
    if (chooseEncryption) VexAlertDialog(
        onDismissRequest = { chooseEncryption = false },
        title = { Text("Modo de criptografia") },
        text = {
            Column(Modifier.selectableGroup()) {
                TorrentEncryption.entries.forEach { mode ->
                    SettingsRadioRow(mode.label, selected = options.encryption == mode) {
                        save { it.copy(encryption = mode) }
                        chooseEncryption = false
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { chooseEncryption = false }) { Text("Fechar") } },
    )
}

@Composable private fun torrentFolderLabel(value: String?, empty: String): String {
    val context = LocalContext.current
    val label by produceState<String?>(null, value) {
        this.value = withContext(Dispatchers.IO) {
            value?.let { raw -> runCatching { DocumentFile.fromTreeUri(context, Uri.parse(raw))?.name }.getOrNull() }
        }
    }
    return if (value == null) empty else label ?: "Pasta selecionada"
}

@Composable private fun TorrentGroup(title: String) {
    SettingsSectionLabel(title)
}

@Composable private fun TorrentSwitch(icon: ImageVector, label: String, note: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    SettingsToggleRow(label, note, checked, enabled, icon = icon, onChange = change)
}

@Composable private fun TorrentSettingRow(icon: ImageVector, label: String, note: String, enabled: Boolean, action: () -> Unit) {
    SettingsActionRow(label, note, enabled = enabled, icon = icon, onClick = action)
}

private data class TorrentEdit(val title: String, val initial: String, val hint: String,
    val numeric: Boolean = false, val onSave: (String) -> Boolean)
private data class TorrentConfirmation(val title: String, val detail: String, val onConfirm: () -> Unit)

@Composable private fun TorrentEditDialog(edit: TorrentEdit, close: () -> Unit) {
    var input by remember { mutableStateOf(edit.initial) }
    var invalid by remember { mutableStateOf(false) }
    VexAlertDialog(onDismissRequest = close, title = { Text(edit.title) },
        text = {
            OutlinedTextField(input, { input = it.take(if (edit.numeric) 6 else 8192); invalid = false },
                modifier = Modifier.fillMaxWidth(), isError = invalid, singleLine = edit.numeric,
                maxLines = if (edit.numeric) 1 else 6,
                keyboardOptions = KeyboardOptions(keyboardType = if (edit.numeric) KeyboardType.Number else KeyboardType.Uri),
                supportingText = { Text(if (invalid) "Valor inválido. ${edit.hint}" else edit.hint) })
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancelar") } },
        confirmButton = { TextButton(onClick = { if (edit.onSave(input)) close() else invalid = true }) { Text("Salvar") } },
    )
}
