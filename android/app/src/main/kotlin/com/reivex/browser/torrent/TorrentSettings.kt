package com.reivex.browser.torrent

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
import com.reivex.browser.settings.SettingsSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TorrentSettings(queue: TorrentQueue) {
    var options by remember { mutableStateOf(queue.readOptions()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<TorrentEdit?>(null) }
    var chooseEncryption by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<TorrentConfirmation?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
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
            TorrentSwitch("Ativar torrents", "Permite usar o módulo e a rede BitTorrent.", options.enabled) {
                save { old -> old.copy(enabled = it) }
            }
            TorrentSwitch("Baixar torrents", "Controla novos downloads e itens na fila.", options.downloading, options.enabled) {
                save { old -> old.copy(downloading = it) }
            }
            TorrentSwitch("Baixar em sequência", "Usada em novos downloads e ao retomar. A reprodução progressiva ainda pode antecipar trechos necessários.",
                options.sequentialDownload, options.enabled) { on -> save { it.copy(sequentialDownload = on) } }
            TorrentSettingRow("Rastreadores padrão", if (options.defaultTrackers.isEmpty()) "Desativado" else
                "${options.defaultTrackers.size} rastreador(es). Nunca são adicionados a torrents privados.", options.enabled) {
                dialog = TorrentEdit("Rastreadores padrão", options.defaultTrackers.joinToString("\n"),
                    "Até 20 URLs HTTP, HTTPS ou UDP, uma por linha. Deixe vazio para desativar.") { raw ->
                    val trackers = defaultTorrentTrackers(raw) ?: return@TorrentEdit false
                    save { it.copy(defaultTrackers = trackers) }
                    true
                }
            }
            TorrentSettingRow("Limite de download", limitText(options.maxDownloadKiB, "KiB/s", "Sem limite"), options.enabled) {
                number("Limite de download (KiB/s; 0 = sem limite)", options.maxDownloadKiB, 0..65536) { old, n ->
                    old.copy(maxDownloadKiB = n)
                }
            }
            TorrentSettingRow("Limite de envio durante o download", "${options.maxUploadKiB} KiB/s", options.enabled) {
                number("Envio durante download (KiB/s)", options.maxUploadKiB, 16..4096) { old, n -> old.copy(maxUploadKiB = n) }
            }
        }
        item {
            TorrentGroup("Semeadura")
            TorrentSwitch("Semear torrents", "Continua enviando dados após concluir.", options.seeding, options.enabled) { on ->
                if (!on) save { it.copy(seeding = false) }
                else confirm("Ativar semeadura?", "O aparelho poderá enviar arquivos concluídos aos pares e consumir dados.") {
                    it.copy(seeding = true)
                }
            }
            val enabled = options.enabled && options.seeding
            TorrentSettingRow("Semeaduras simultâneas", options.simultaneousSeeds.toString(), enabled) {
                number("Semeaduras simultâneas", options.simultaneousSeeds, 1..16) { old, n -> old.copy(simultaneousSeeds = n) }
            }
            TorrentSettingRow("Velocidade de upload", limitText(options.seedUploadKiB, "KiB/s", "Sem limite"), enabled) {
                number("Envio das sementes (KiB/s; 0 = sem limite)", options.seedUploadKiB, 0..65536) { old, n ->
                    old.copy(seedUploadKiB = n)
                }
            }
            TorrentSettingRow("Limitar proporção de compartilhamento", limitText(options.seedRatioPercent, "%"), enabled) {
                number("Proporção em % (100% = 1:1; 0 = desativado)", options.seedRatioPercent, 0..10000) { old, n ->
                    old.copy(seedRatioPercent = n)
                }
            }
            TorrentSettingRow("Limitar tempo de semeadura", limitText(options.seedMinutes, "min"), enabled) {
                number("Tempo em minutos (0 = desativado)", options.seedMinutes, 0..10080) { old, n -> old.copy(seedMinutes = n) }
            }
        }
        item {
            TorrentGroup("Armazenamento")
            TorrentSwitch("Configurações individuais", "Use preferências de pasta e organização próprias para torrents.",
                options.separateStorage, options.enabled) { on -> save { it.copy(separateStorage = on) } }
            val enabled = options.enabled && options.separateStorage
            TorrentSwitch("Catalogar", "Cria uma pasta separada para cada torrent salvo.", options.catalog, enabled) { on ->
                save { it.copy(catalog = on) }
            }
            TorrentSettingRow("Pasta para os arquivos", torrentFolderLabel(options.outputTree, "Escolher ao salvar"), enabled) {
                runCatching { outputPicker.launch(null) }.onFailure { error = "Seletor de pasta indisponível." }
            }
            if (enabled && options.outputTree != null) TextButton(
                onClick = { save { it.copy(outputTree = null) } }, modifier = Modifier.padding(horizontal = 12.dp),
            ) { Text("Escolher a pasta ao salvar") }
        }
        item {
            TorrentGroup("Monitoramento")
            TorrentSwitch("Adicionar torrents automaticamente", "Importa arquivos .torrent da pasta autorizada.",
                options.autoAdd, options.enabled) { on ->
                if (!on) save { it.copy(autoAdd = false) }
                else confirm("Adicionar automaticamente?", "Arquivos válidos da pasta selecionada entram na fila sem outra confirmação.") {
                    it.copy(autoAdd = true)
                }
            }
            TorrentSwitch("Remover torrents adicionados", "Apaga apenas o .torrent original depois de importado e agendado.",
                options.removeImported, options.enabled && options.autoAdd && watchWritable) { on ->
                if (!on) save { it.copy(removeImported = false) }
                else confirm("Remover descritores importados?", "O arquivo .torrent original será excluído da pasta monitorada. Arquivos baixados não são apagados.") {
                    it.copy(removeImported = true)
                }
            }
            TorrentSettingRow("Diretório de monitoramento", torrentFolderLabel(options.watchTree, "Escolher pasta"),
                options.enabled && options.autoAdd) {
                runCatching { watchPicker.launch(null) }.onFailure { error = "Seletor de pasta indisponível." }
            }
            Text("O Android faz a busca periodicamente, a partir de 15 minutos, e pode atrasá-la em segundo plano.",
                Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        item {
            TorrentGroup("Limites de conexões")
            TorrentSettingRow("Número de conexões", options.globalConnections.toString(), options.enabled) {
                number("Conexões no total", options.globalConnections, 10..1000) { old, n -> old.copy(globalConnections = n) }
            }
            TorrentSettingRow("Número de conexões por torrent", options.perTorrentConnections.toString(), options.enabled) {
                number("Conexões por torrent", options.perTorrentConnections, 2..500) { old, n -> old.copy(perTorrentConnections = n) }
            }
            TorrentSettingRow("Slots de upload por torrent", options.uploadSlots.toString(), options.enabled) {
                number("Slots de upload", options.uploadSlots, 1..50) { old, n -> old.copy(uploadSlots = n) }
            }
        }
        item {
            TorrentGroup("Descoberta e transporte")
            TorrentSwitch("Usar DHT", "Descobre pares sem um rastreador.", options.dht, options.enabled) { on -> save { it.copy(dht = on) } }
            TorrentSwitch("Usar LSD", "Descobre pares na rede local. Inativo no modo anônimo.", options.lsd,
                options.enabled && !options.anonymous) { on -> save { it.copy(lsd = on) } }
            TorrentSwitch("Usar uTP", "Permite conexões BitTorrent por UDP.", options.utp, options.enabled) { on -> save { it.copy(utp = on) } }
            TorrentSwitch("Usar UPnP", "Solicita encaminhamento de porta no roteador.", options.upnp,
                options.enabled && options.incoming && !options.anonymous) { on -> save { it.copy(upnp = on) } }
            TorrentSwitch("Usar NAT-PMP", "Alternativa para mapear a porta no roteador.", options.natPmp,
                options.enabled && options.incoming && !options.anonymous) { on -> save { it.copy(natPmp = on) } }
            TorrentSwitch("Aceitar conexões de entrada", "Permite que pares iniciem conexões TCP/uTP.", options.incoming, options.enabled) { on ->
                save { it.copy(incoming = on) }
            }
            TorrentSwitch("Modo anônimo", "Reduz identificadores do cliente. Não oculta seu IP dos pares.", options.anonymous, options.enabled) { on ->
                save { it.copy(anonymous = on) }
            }
        }
        item {
            TorrentGroup("Criptografia")
            TorrentSettingRow("Modo de criptografia", options.encryption.label, options.enabled) { chooseEncryption = true }
            val enabled = options.enabled && options.encryption != TorrentEncryption.OFF
            TorrentSwitch("Criptografia nas conexões de entrada", "Aplica o modo à direção de entrada.", options.encryptIncoming,
                enabled && options.incoming) { on -> save { it.copy(encryptIncoming = on) } }
            TorrentSwitch("Criptografia nas conexões de saída", "Aplica o modo à direção de saída.", options.encryptOutgoing,
                enabled) { on -> save { it.copy(encryptOutgoing = on) } }
        }
        item {
            TorrentGroup("Portas")
            TorrentSwitch("Usar porta aleatória", "O sistema escolhe uma porta disponível.", options.randomPort, options.enabled) { on ->
                save { it.copy(randomPort = on) }
            }
            val enabled = options.enabled && !options.randomPort
            TorrentSettingRow("Início do alcance", options.portStart.toString(), enabled) {
                number("Primeira porta da faixa", options.portStart, 1024..65535) { old, n ->
                    old.copy(portStart = n, portEnd = old.portEnd.coerceIn(n, minOf(65535, n + 100)))
                }
            }
            TorrentSettingRow("Fim do alcance", options.portEnd.toString(), enabled) {
                number("Última porta da faixa", options.portEnd, options.portStart..minOf(65535, options.portStart + 100)) { old, n ->
                    old.copy(portEnd = n)
                }
            }
        }
    }
    dialog?.let { edit -> TorrentEditDialog(edit) { dialog = null } }
    confirmation?.let { pending ->
        AlertDialog(onDismissRequest = { confirmation = null }, title = { Text(pending.title) },
            text = { Text(pending.detail) },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancelar") } },
            confirmButton = { TextButton(onClick = { confirmation = null; pending.onConfirm() }) { Text("Ativar") } })
    }
    if (chooseEncryption) AlertDialog(
        onDismissRequest = { chooseEncryption = false },
        title = { Text("Modo de criptografia") },
        text = {
            Column {
                TorrentEncryption.entries.forEach { mode ->
                    TextButton(onClick = { save { it.copy(encryption = mode) }; chooseEncryption = false }) {
                        Text(if (options.encryption == mode) "${mode.label} (atual)" else mode.label)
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

@Composable private fun TorrentSwitch(label: String, note: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    ListItem(headlineContent = { Text(label) }, supportingContent = { Text(note) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        trailingContent = { SettingsSwitch(checked, onCheckedChange = change, enabled = enabled,
            modifier = Modifier.padding(start = 8.dp)) })
}

@Composable private fun TorrentSettingRow(label: String, note: String, enabled: Boolean, action: () -> Unit) {
    ListItem(headlineContent = { Text(label) }, supportingContent = { Text(note) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
        trailingContent = { TextButton(onClick = action, enabled = enabled) { Text("Editar") } })
}

private data class TorrentEdit(val title: String, val initial: String, val hint: String,
    val numeric: Boolean = false, val onSave: (String) -> Boolean)
private data class TorrentConfirmation(val title: String, val detail: String, val onConfirm: () -> Unit)

@Composable private fun TorrentEditDialog(edit: TorrentEdit, close: () -> Unit) {
    var input by remember { mutableStateOf(edit.initial) }
    var invalid by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close, title = { Text(edit.title) },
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
