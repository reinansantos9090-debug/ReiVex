package com.reivex.browser.downloads

import androidx.compose.foundation.selection.selectableGroup
import com.reivex.browser.settings.SettingsRadioRow
import com.reivex.browser.settings.SettingsToggleRow
import com.reivex.browser.settings.SettingsActionRow
import com.reivex.browser.ui.components.VexAlertDialog
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoDelete
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Http
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pin
import androidx.compose.material.icons.rounded.PublicOff
import androidx.compose.material.icons.rounded.PublishedWithChanges
import androidx.compose.material.icons.rounded.RestorePage
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.StayCurrentPortrait
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.ViewCarousel
import androidx.compose.material.icons.rounded.WifiLock
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.reivex.browser.settings.SettingsHeader
import com.reivex.browser.settings.SettingsSectionLabel
import com.reivex.browser.settings.SettingsSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class AdvancedControl(val flag: AdvancedDownloadFlag, val icon: ImageVector, val title: String, val detail: String)

private val advancedGroups = listOf(
    "Energia" to listOf(
        AdvancedControl(AdvancedDownloadFlag.SCREEN, Icons.Rounded.StayCurrentPortrait, "Manter tela ligada", "Só enquanto uma tela do ReiVex está em primeiro plano."),
        AdvancedControl(AdvancedDownloadFlag.CPU, Icons.Rounded.Memory, "Manter CPU ativa durante downloads", "Não mantém a tela ligada e pode aumentar o consumo de bateria."),
        AdvancedControl(AdvancedDownloadFlag.WIFI, Icons.Rounded.WifiLock, "Manter Wi-Fi ativo durante downloads", "Solicita o bloqueio enquanto há uma transferência por Wi-Fi. O Android pode limitar seu efeito."),
        AdvancedControl(AdvancedDownloadFlag.DEFER_THERMAL, Icons.Rounded.Thermostat, "Adiar downloads quando o aparelho aquecer", "Espera o Android deixar de indicar aquecimento grave antes de iniciar novas transferências da fila HTTP. Não interrompe downloads em andamento nem afeta torrents."),
    ),
    "Vídeos e legendas" to listOf(
        AdvancedControl(AdvancedDownloadFlag.CONVERT_TS, Icons.Rounded.PublishedWithChanges, "Remultiplexar TS de transmissões", "Junta faixas compatíveis no formato de saída escolhido sem reencodificar áudio e vídeo. Não altera arquivos diretos."),
        AdvancedControl(AdvancedDownloadFlag.KEEP_TS, Icons.Rounded.RestorePage, "Salvar TS se a conversão falhar", "Mantém o TS real se o contêiner escolhido não aceitar as faixas."),
        AdvancedControl(AdvancedDownloadFlag.INTERNAL_MEDIA, Icons.Rounded.Storage, "Priorizar armazenamento interno para playlists", "Usa espaço interno para HLS/DASH quando não há um destino específico."),
        AdvancedControl(AdvancedDownloadFlag.CLEAN_LATER, Icons.Rounded.AutoDelete, "Limpar temporários de mídia em segundo plano", "Adia a remoção dos arquivos auxiliares de conversão, sem tocar em downloads concluídos."),
        AdvancedControl(AdvancedDownloadFlag.SUBTITLES, Icons.Rounded.Subtitles, "Detectar legendas no navegador", "Mostra legendas vinculadas a players visíveis, sem baixar automaticamente."),
        AdvancedControl(AdvancedDownloadFlag.CATEGORY_FOLDERS, Icons.Rounded.FolderCopy, "Organizar arquivos em pastas por tipo", "Cria subpastas para novos downloads na pasta padrão do Android. Desligado, mantém uma pasta única, salvo opções de destino específicas."),
        AdvancedControl(AdvancedDownloadFlag.SUBTITLE_VIDEO_FOLDER, Icons.Rounded.VideoLibrary, "Salvar legendas na subpasta Vídeos", "Usa Downloads/ReiVex/Vídeos, a menos que você escolha outra pasta."),
    ),
    "Transferência HTTP" to listOf(
        AdvancedControl(AdvancedDownloadFlag.RANGE_WINDOW, Icons.Rounded.FastForward, "Método de download antecipado", "Reabastece a fila de partes sem esperar toda a rodada. Mantém o número máximo de conexões e exige suporte a faixas."),
        AdvancedControl(AdvancedDownloadFlag.BALANCE_HTTP_TAIL, Icons.Rounded.Balance, "Equilibrar últimas partes HTTP", "Divide o fim de downloads HTTP em partes menores quando há conexões livres. Não se aplica à reprodução progressiva, ao método antecipado ou a downloads com limite de velocidade."),
        AdvancedControl(AdvancedDownloadFlag.ADAPTIVE_HTTP_CONNECTIONS, Icons.Rounded.Speed, "Reduzir conexões quando o servidor limitar", "Se o servidor HTTP responder 429 ou 503, tenta depois com menos conexões para este download. Respeita o Retry-After e não altera a quantidade escolhida manualmente por arquivo."),
        AdvancedControl(AdvancedDownloadFlag.OKHTTP, Icons.Rounded.Http, "Usar OkHttp nas transferências", "Aplica-se às novas requisições do motor HTTP e HLS. Não altera o motor do navegador."),
        AdvancedControl(AdvancedDownloadFlag.PREALLOCATE, Icons.Rounded.DataUsage, "Reservar tamanho do arquivo antecipadamente", "Prepara a extensão do arquivo em HTTP segmentado quando o tamanho é conhecido. Não antecipa progresso."),
    ),
    "Guias e entrada de links" to listOf(
        AdvancedControl(AdvancedDownloadFlag.SHOW_COUNT, Icons.Rounded.Pin, "Mostrar contagem nas guias", "Exibe a quantidade de downloads ao lado do filtro."),
        AdvancedControl(AdvancedDownloadFlag.PREFER_SHARED, Icons.Rounded.Share, "Revisar links compartilhados no gerenciador", "Prioriza Downloads ao receber um link sem escolher ReiVex Browser; não inicia sozinho."),
        AdvancedControl(AdvancedDownloadFlag.DISABLE_APP_URLS, Icons.Rounded.LinkOff, "Desativar abertura de URLs em Downloads", "Retira o gerenciador da lista de abertura de links HTTP/HTTPS do Android."),
        AdvancedControl(AdvancedDownloadFlag.DISABLE_BROWSER_URLS, Icons.Rounded.PublicOff, "Desativar abertura de URLs no navegador", "Retira o navegador integrado da lista de abertura de links HTTP/HTTPS do Android."),
    ),
)

@Composable
internal fun DownloadAdvancedScreen(onBack: () -> Unit, onFilters: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { DownloadAdvancedPreferences(context) }
    val historyRetention = remember(context) { DownloadHistoryRetention(context) }
    val execution by produceState(DownloadHttpExecution.EXISTING, context) {
        value = DownloadHttpExecution.from(ReiVexPreferences(context).getPreference(DOWNLOAD_HTTP_EXECUTION, ""))
    }
    var retentionSelection by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var note by remember { mutableStateOf<String?>(null) }
    var hostCount by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf("") }
    var delayText by remember { mutableStateOf("") }
    var dailyTarget by remember { mutableStateOf("0") }
    var monthlyTarget by remember { mutableStateOf("0") }
    val trafficTargets = remember(revision) { downloadTrafficBudgetTargets(context) }
    val trafficStatus by produceState(DownloadTrafficBudgetStatus(), revision, menu) {
        if (trafficTargets.enabled) value = withContext(Dispatchers.IO) { downloadTrafficBudgetStatus(context, System.currentTimeMillis(), trafficTargets) }
    }
    var busy by remember { mutableStateOf(false) }
    fun task(failure: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true; note = null
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { note = failure }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) { hostCount = withContext(Dispatchers.IO) { BrowserCustomHosts.load(context) } }
    val importHosts = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) task("Não foi possível importar. Use uma lista de domínios ou um arquivo hosts de até 2 MB.") {
            hostCount = withContext(Dispatchers.IO) { BrowserCustomHosts.replace(context, uri) }
        }
    }
    var zipRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key?.startsWith("auto_zip_") == true) zipRevision++
        }
        prefs.store.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.store.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    val automaticZipTree = remember(zipRevision) { prefs.automaticZipTree }
    val zipTreeName by produceState<String?>(null, automaticZipTree) {
        value = withContext(Dispatchers.IO) { downloadTreeName(context, automaticZipTree) }
    }
    val chooseAutomaticZipTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) task("O Android não autorizou a gravação nessa pasta. Escolha outra pasta.") {
            withContext(Dispatchers.IO) { persistDownloadTree(context, uri) }
            prefs.setAutomaticZipTree(uri)
        }
    }
    val automaticZipEnabled = remember(zipRevision) { prefs.automaticZipEnabled }
    val automaticZipResult = remember(zipRevision) { prefs.automaticZipLastResult }
    val names by produceState(emptyList<Pair<ComponentName, String>>(), menu) {
        if (menu == "opener") value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val probe = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://${context.packageName}.downloads/completed/example"), "*/*")
            pm.queryIntentActivities(probe, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                .filter { it.activityInfo.packageName != context.packageName && it.activityInfo.exported }
                .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) to it.loadLabel(pm).toString() }
                .distinctBy { it.first }.sortedBy { it.second.lowercase() }
        }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        SettingsHeader("Configurações avançadas", onBack = onBack)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        note?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                AdvancedHeading("Arquivos e filtros")
                AdvancedRow(Icons.Rounded.OpenInNew, "Aplicativo padrão para abrir arquivos", remember(revision) { prefs.defaultOpener }?.let { opener ->
                    runCatching { context.packageManager.getActivityInfo(opener, 0).loadLabel(context.packageManager).toString() }
                        .getOrDefault("Aplicativo selecionado")
                } ?: "Perguntar ao abrir") { menu = "opener" }
                AdvancedRow(Icons.Rounded.FilterList, "Gerenciar hosts e filtros", "$hostCount domínios importados") { menu = "hosts" }
                SettingsToggleRow("Descompactar ZIP automaticamente",
                    "Extrai novos ZIPs concluídos em segundo plano. Mantém o original e pode usar mais espaço e bateria.",
                    automaticZipEnabled, enabled = !busy, icon = Icons.Rounded.Unarchive) { enabled ->
                        if (enabled) {
                            task("Escolha uma pasta com permissão de gravação antes de ativar.") {
                                val writable = withContext(Dispatchers.IO) {
                                    val tree = selectedDownloadTree(context, prefs.automaticZipTree)
                                    tree?.let { androidx.documentfile.provider.DocumentFile.fromTreeUri(context, it) }
                                        ?.let { it.isDirectory && it.canWrite() } == true
                                }
                                check(writable)
                                prefs.setAutomaticZipEnabled(true)
                            }
                        } else {
                            prefs.setAutomaticZipEnabled(false)
                        }
                }
                AdvancedRow(Icons.Rounded.FolderZip, "Pasta de extração de ZIP", zipTreeName ?: "Escolher ou autorizar uma pasta separada") {
                    if (!busy) chooseAutomaticZipTree.launch(null)
                }
                if (automaticZipResult != null) {
                    Text(automaticZipResult, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            advancedGroups.forEach { (group, controls) ->
                item(key = group) { AdvancedHeading(group) }
                if (group == "Transferência HTTP") item(key = "httpTarget") {
                    val detail = when {
                        !trafficTargets.enabled -> "Desativadas"
                        trafficStatus.unavailable -> "Contagem indisponível; novos downloads não são adiados"
                        trafficStatus.deferUntil != null -> "Meta atingida; novas transferências HTTP estão aguardando"
                        else -> "Aplicadas somente a novas transferências HTTP"
                    }
                    AdvancedRow(Icons.Rounded.TrackChanges, "Metas de tráfego HTTP (UTC)", detail) {
                        if (!busy) {
                            dailyTarget = (trafficTargets.dayBytes / 1_048_576L).toString()
                            monthlyTarget = (trafficTargets.monthBytes / 1_048_576L).toString()
                            menu = "traffic-target"
                        }
                    }
                }
                if (group == "Vídeos e legendas") item(key = "streamOutputFormat") {
                    val format = remember(revision) { prefs.streamOutputFormat }
                    AdvancedRow(Icons.Rounded.Movie, "Formato de saída das transmissões", "${format.name} · Novos downloads HLS e DASH") {
                        menu = "stream-format"
                    }
                }
                controls.filter { it.flag != AdvancedDownloadFlag.DEFER_THERMAL || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q }
                    .filter { control ->
                        (execution == DownloadHttpExecution.EXISTING ||
                            control.flag !in setOf(AdvancedDownloadFlag.RANGE_WINDOW, AdvancedDownloadFlag.BALANCE_HTTP_TAIL)) &&
                            (execution != DownloadHttpExecution.TURBO || control.flag != AdvancedDownloadFlag.ADAPTIVE_HTTP_CONNECTIONS)
                    }
                    .forEach { item(key = it.flag.key) {
                    val checked = remember(revision) { prefs.enabled(it.flag) }
                    val enabled = it.flag != AdvancedDownloadFlag.KEEP_TS ||
                        remember(revision) { prefs.enabled(AdvancedDownloadFlag.CONVERT_TS) }
                    SettingsToggleRow(it.title, it.detail, checked, enabled, icon = it.icon) { active ->
                            runCatching {
                                prefs.set(it.flag, active)
                                revision++
                                if (it.flag == AdvancedDownloadFlag.SCREEN) {
                                    var wrapper = context
                                    while (wrapper is ContextWrapper && wrapper !is Activity && wrapper.baseContext !== wrapper) wrapper = wrapper.baseContext
                                    (wrapper as? Activity)?.let(prefs::applyScreenPolicy)
                                }
                            }.onFailure { note = "O Android não conseguiu aplicar essa opção." }
                    }
                } }
            }
            item {
                AdvancedHeading("Guias e entrada de links")
                AdvancedRow(Icons.Rounded.EventAvailable, "Adicionar novos links ao agendamento", if (remember(revision) { prefs.scheduleMinutes } > 0)
                    "Aguardar ${prefs.scheduleMinutes} min após adicionar" else "Começar normalmente") {
                    delayText = prefs.scheduleMinutes.toString(); menu = "delay"
                }
                AdvancedRow(Icons.Rounded.ViewCarousel, "Selecionar guias visíveis", remember(revision) { prefs.filters }.joinToString(", ") { it.label }) { menu = "visibility" }
                AdvancedHeading("Automação")
                SettingsToggleRow(
                    "Verificar a fila ao ligar o Android",
                    "Pede ao Android para retomar tarefas pendentes quando puder, sem abrir o app. Respeita fila, rede, bateria e pausas.",
                    remember(revision) { DownloadBootAutomation.isEnabled(context) }, enabled = !busy,
                    icon = Icons.Rounded.EventAvailable,
                ) { enabled ->
                    task("Não foi possível salvar a recuperação ao ligar.") {
                        withContext(Dispatchers.IO) { DownloadBootAutomation.setEnabled(context, enabled) }
                        revision++
                    }
                }
                AdvancedHeading("Manutenção")
                val retentionDays = remember(revision) { historyRetention.days() }
                AdvancedRow(Icons.Rounded.History, "Limpeza automática do histórico",
                    if (retentionDays == 0) "Desativada" else "Remover registros concluídos após $retentionDays dias") {
                    retentionSelection = retentionDays
                    menu = "history-retention"
                }
                AdvancedRow(Icons.Rounded.CleaningServices, "Remover sobras de arquivos", "Limpa apenas temporários já separados da transferência.") { menu = "cleanup" }
            }
        }
    }

    when (menu) {
        "stream-format" -> VexAlertDialog(onDismissRequest = { menu = "" },
            title = { Text("Formato de saída das transmissões") },
            text = {
                Column(Modifier.selectableGroup()) {
                    Text("Aplica-se a novas transmissões HLS e DASH. Arquivos diretos mantêm seu formato.")
                    StreamOutputFormat.entries.forEach { format ->
                        SettingsRadioRow(format.name,
                            if (format == StreamOutputFormat.MP4) "Ampla compatibilidade." else "Aceita mais tipos de áudio e legendas.",
                            selected = prefs.streamOutputFormat == format) {
                            prefs.streamOutputFormat = format
                            revision++
                            menu = ""
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { menu = "" }) { Text("Fechar") } })
        "opener" -> VexAlertDialog(onDismissRequest = { menu = "" }, title = { Text("Aplicativo para abrir arquivos") },
            text = { Column(Modifier.heightIn(max = 360.dp)) {
                TextButton(onClick = { prefs.defaultOpener = null; revision++; menu = "" }) { Text("Sempre perguntar") }
                LazyColumn {
                    items(names.size) { i ->
                        val (component, title) = names[i]
                        TextButton(onClick = { prefs.defaultOpener = component; revision++; menu = "" }) { Text(title) }
                    }
                }
            } },
            confirmButton = { TextButton(onClick = { menu = "" }) { Text("Fechar") } })
        "hosts" -> VexAlertDialog(onDismissRequest = { menu = "" }, title = { Text("Hosts e filtros") },
            text = { Text("Importe domínios, um por linha, arquivos hosts ou regras de domínio no formato ||domínio^. O bloqueio não se aplica a páginas principais ou verificações essenciais.") },
            confirmButton = { TextButton(onClick = { menu = ""; importHosts.launch(arrayOf("text/*", "application/octet-stream")) }) { Text("Importar lista") } },
            dismissButton = {
                Row {
                    if (hostCount > 0) TextButton(onClick = { menu = "remove-hosts" }) { Text("Remover lista") }
                    TextButton(onClick = { menu = ""; onFilters() }) { Text("Filtros integrados") }
                }
            })
        "remove-hosts" -> VexAlertDialog(onDismissRequest = { menu = "" }, title = { Text("Remover lista importada?") },
            text = { Text("Os filtros integrados do ReiVex serão mantidos.") },
            dismissButton = { TextButton(onClick = { menu = "" }) { Text("Cancelar") } },
            confirmButton = { TextButton(onClick = {
                menu = ""
                task("Não foi possível remover a lista.") {
                    withContext(Dispatchers.IO) { BrowserCustomHosts.clear(context) }; hostCount = 0
                }
            }) { Text("Remover") } })
        "traffic-target" -> VexAlertDialog(onDismissRequest = { menu = "" },
            title = { Text("Metas de tráfego HTTP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Ao atingir uma meta, o ReiVex deixa de iniciar novos downloads medidos. Os que já começaram continuam e podem ultrapassar a meta. Não é um limite geral de internet e não abrange transmissões HLS/DASH já identificadas, torrents, SFTP ou FTPS.")
                    Text("A contagem inclui bytes lidos novamente e vira ao início do dia ou do mês em UTC. Use 0 para desativar a meta.")
                    trafficStatus.usage?.let { usage ->
                        Text("Hoje: ${android.text.format.Formatter.formatFileSize(context, usage.todayBytes)} · Mês: ${android.text.format.Formatter.formatFileSize(context, usage.monthBytes)}")
                        if (!usage.hasFullDayCoverage || !usage.hasFullMonthCoverage) Text("A contagem de um dos períodos ainda está parcial.")
                    }
                    OutlinedTextField(dailyTarget, { dailyTarget = it.filter { c -> c in '0'..'9' }.take(7) },
                        label = { Text("Meta diária (MiB)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(monthlyTarget, { monthlyTarget = it.filter { c -> c in '0'..'9' }.take(7) },
                        label = { Text("Meta mensal (MiB)") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && (dailyTarget.toLongOrNull() ?: -1L) in 0..MAX_HTTP_TARGET_MIB &&
                    (monthlyTarget.toLongOrNull() ?: -1L) in 0..MAX_HTTP_TARGET_MIB, onClick = {
                    val day = dailyTarget.toLong().toString()
                    val month = monthlyTarget.toLong().toString()
                    menu = ""
                    task("Não foi possível aplicar as metas de tráfego.") {
                        withContext(Dispatchers.IO) {
                            check(prefs.store.edit().putString(DOWNLOAD_HTTP_TARGET_DAY_MIB, day)
                                .putString(DOWNLOAD_HTTP_TARGET_MONTH_MIB, month).commit())
                        }
                        revision++
                        DownloadScheduling.schedule(context, userInitiated = false, ensureSuccessor = true)
                    }
                }) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = { menu = "" }) { Text("Cancelar") } })
        "delay" -> VexAlertDialog(onDismissRequest = { menu = "" }, title = { Text("Agendar novos links") },
            text = {
                OutlinedTextField(delayText, { delayText = it.filter(Char::isDigit).take(4) }, singleLine = true,
                    label = { Text("Minutos de espera (0 = desativado)") })
            },
            confirmButton = { TextButton(enabled = (delayText.toIntOrNull() ?: -1) in 0..1440, onClick = {
                prefs.scheduleMinutes = delayText.toInt(); revision++; menu = ""
            }) { Text("Salvar") } },
            dismissButton = { TextButton(onClick = { menu = "" }) { Text("Cancelar") } })
        "visibility" -> VexAlertDialog(onDismissRequest = { menu = "" }, title = { Text("Guias visíveis em Downloads") },
            text = {
                Column {
                    AdvancedDownloadFilter.entries.forEach { filter ->
                        val selected = remember(revision) { prefs.filters }
                        val checked = filter in selected
                        ListItem(headlineContent = { Text(filter.label) }, colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.clip(RoundedCornerShape(16.dp)),
                            trailingContent = { Checkbox(checked, onCheckedChange = { active ->
                                val current = prefs.filters
                                if (active || current.size > 1) {
                                    prefs.filters = if (active) current + filter else current - filter
                                    revision++
                                }
                            }, enabled = !checked || selected.size > 1) })
                    }
                }
            },
            confirmButton = { TextButton(onClick = { menu = "" }) { Text("Concluir") } })
        "history-retention" -> VexAlertDialog(
            onDismissRequest = { menu = "" }, title = { Text("Limpeza automática do histórico") },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                    Text("Remove do histórico apenas registros concluídos com data conhecida. Os arquivos " +
                        "continuam nas pastas onde foram salvos. A limpeza não pode ser desfeita e pode atrasar " +
                        "conforme o Android. Não afeta torrents nem a fila ativa.")
                    DownloadHistoryRetentionPolicy.periods.forEach { days ->
                        SettingsRadioRow(if (days == 0) "Nunca" else "Após $days dias", "",
                            selected = retentionSelection == days) { retentionSelection = days }
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                val selected = retentionSelection
                menu = ""
                task("Não foi possível confirmar a limpeza automática. Confira a opção.") {
                    try {
                        withContext(Dispatchers.IO) { historyRetention.update(selected) }
                    } finally {
                        revision++
                    }
                    note = if (selected == 0) "Limpeza automática desativada."
                    else "Limpeza automática programada para registros com mais de $selected dias."
                }
            }) { Text("Salvar") } },
            dismissButton = { TextButton(onClick = { menu = "" }) { Text("Cancelar") } },
        )
        "cleanup" -> VexAlertDialog(onDismissRequest = { menu = "" }, title = { Text("Remover sobras?") },
            text = { Text("Arquivos concluídos, itens pausados e partes em uso serão preservados.") },
            confirmButton = { TextButton(onClick = {
                menu = ""
                task("Não foi possível limpar os temporários.") {
                    val deleted = withContext(Dispatchers.IO) { DownloadAdvancedCleanup.clear(context) }
                    note = if (deleted == 0) "Nenhuma sobra encontrada." else "$deleted arquivo(s) temporário(s) removido(s)."
                }
            }) { Text("Limpar") } },
            dismissButton = { TextButton(onClick = { menu = "" }) { Text("Cancelar") } })
    }
}

@Composable private fun AdvancedHeading(title: String) {
    SettingsSectionLabel(title)
}

@Composable private fun AdvancedRow(icon: ImageVector, title: String, detail: String, action: () -> Unit) {
    SettingsActionRow(title, detail, icon = icon, onClick = action)
}
