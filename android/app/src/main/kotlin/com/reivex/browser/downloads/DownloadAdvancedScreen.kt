package com.reivex.browser.downloads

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
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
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

private data class AdvancedControl(val flag: AdvancedDownloadFlag, val title: String, val detail: String)

private val advancedGroups = listOf(
    "Energia" to listOf(
        AdvancedControl(AdvancedDownloadFlag.SCREEN, "Manter tela ligada", "Só enquanto uma tela do ReiVex está em primeiro plano."),
        AdvancedControl(AdvancedDownloadFlag.CPU, "Manter CPU ativa durante downloads", "Não mantém a tela ligada e pode aumentar o consumo de bateria."),
        AdvancedControl(AdvancedDownloadFlag.WIFI, "Manter Wi-Fi ativo durante downloads", "Solicita o bloqueio enquanto há uma transferência por Wi-Fi. O Android pode limitar seu efeito."),
        AdvancedControl(AdvancedDownloadFlag.DEFER_THERMAL, "Adiar downloads quando o aparelho aquecer", "Espera o Android deixar de indicar aquecimento grave antes de iniciar novas transferências da fila HTTP. Não interrompe downloads em andamento nem afeta torrents."),
    ),
    "Vídeos e legendas" to listOf(
        AdvancedControl(AdvancedDownloadFlag.CONVERT_TS, "Remultiplexar TS de transmissões", "Junta faixas compatíveis no formato de saída escolhido sem reencodificar áudio e vídeo. Não altera arquivos diretos."),
        AdvancedControl(AdvancedDownloadFlag.KEEP_TS, "Salvar TS se a conversão falhar", "Mantém o TS real se o contêiner escolhido não aceitar as faixas."),
        AdvancedControl(AdvancedDownloadFlag.INTERNAL_MEDIA, "Priorizar armazenamento interno para playlists", "Usa espaço interno para HLS/DASH quando não há um destino específico."),
        AdvancedControl(AdvancedDownloadFlag.CLEAN_LATER, "Limpar temporários de mídia em segundo plano", "Adia a remoção dos arquivos auxiliares de conversão, sem tocar em downloads concluídos."),
        AdvancedControl(AdvancedDownloadFlag.SUBTITLES, "Detectar legendas no navegador", "Mostra legendas vinculadas a players visíveis, sem baixar automaticamente."),
        AdvancedControl(AdvancedDownloadFlag.CATEGORY_FOLDERS, "Organizar arquivos em pastas por tipo", "Cria subpastas para novos downloads na pasta padrão do Android. Desligado, mantém uma pasta única, salvo opções de destino específicas."),
        AdvancedControl(AdvancedDownloadFlag.SUBTITLE_VIDEO_FOLDER, "Salvar legendas na subpasta Vídeos", "Usa Downloads/ReiVex/Vídeos, a menos que você escolha outra pasta."),
    ),
    "Transferência HTTP" to listOf(
        AdvancedControl(AdvancedDownloadFlag.RANGE_WINDOW, "Método de download antecipado", "Reabastece a fila de partes sem esperar toda a rodada. Mantém o número máximo de conexões e exige suporte a faixas."),
        AdvancedControl(AdvancedDownloadFlag.BALANCE_HTTP_TAIL, "Equilibrar últimas partes HTTP", "Divide o fim de downloads HTTP em partes menores quando há conexões livres. Não se aplica à reprodução progressiva, ao método antecipado ou a downloads com limite de velocidade."),
        AdvancedControl(AdvancedDownloadFlag.ADAPTIVE_HTTP_CONNECTIONS, "Ajustar partes e conexões HTTP automaticamente", "Dimensiona as partes pelo teto configurado para o servidor, quando aplicável. Para HTTP 429 ou 503, tenta depois com menos conexões e respeita o Retry-After. Não muda a escolha manual por arquivo."),
        AdvancedControl(AdvancedDownloadFlag.VERIFIED_METALINK, "Retomar Metalink entre espelhos HTTPS", "Opção para novos downloads no destino padrão, com pelo menos dois espelhos e hashes por parte de até 4 MiB. Não há reprodução antes da verificação do arquivo inteiro."),
        AdvancedControl(AdvancedDownloadFlag.OKHTTP, "Usar OkHttp nas transferências", "Aplica-se às novas requisições do motor HTTP e HLS. Não altera o motor do navegador."),
        AdvancedControl(AdvancedDownloadFlag.PREALLOCATE, "Reservar tamanho do arquivo antecipadamente", "Prepara a extensão do arquivo em HTTP segmentado quando o tamanho é conhecido. Não antecipa progresso."),
    ),
    "Guias e entrada de links" to listOf(
        AdvancedControl(AdvancedDownloadFlag.SHOW_COUNT, "Mostrar contagem nas guias", "Exibe a quantidade de downloads ao lado do filtro."),
        AdvancedControl(AdvancedDownloadFlag.PREFER_SHARED, "Revisar links compartilhados no gerenciador", "Prioriza Downloads ao receber um link sem escolher ReiVex Browser; não inicia sozinho."),
        AdvancedControl(AdvancedDownloadFlag.DISABLE_APP_URLS, "Desativar abertura de URLs em Downloads", "Retira o gerenciador da lista de abertura de links HTTP/HTTPS do Android."),
        AdvancedControl(AdvancedDownloadFlag.DISABLE_BROWSER_URLS, "Desativar abertura de URLs no navegador", "Retira o navegador integrado da lista de abertura de links HTTP/HTTPS do Android."),
    ),
)

@Composable
internal fun DownloadAdvancedScreen(onBack: () -> Unit, onFilters: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { DownloadAdvancedPreferences(context) }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var note by remember { mutableStateOf<String?>(null) }
    var hostCount by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf("") }
    var delayText by remember { mutableStateOf("") }
    var dailyTarget by remember { mutableStateOf("0") }
    var monthlyTarget by remember { mutableStateOf("0") }
    var activeTargetHold by remember { mutableStateOf(false) }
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
                AdvancedRow("Aplicativo padrão para abrir arquivos", remember(revision) { prefs.defaultOpener }?.let { opener ->
                    runCatching { context.packageManager.getActivityInfo(opener, 0).loadLabel(context.packageManager).toString() }
                        .getOrDefault("Aplicativo selecionado")
                } ?: "Perguntar ao abrir") { menu = "opener" }
                AdvancedRow("Gerenciar hosts e filtros", "$hostCount domínios importados") { menu = "hosts" }
                ListItem(
                    headlineContent = { Text("Descompactar ZIP automaticamente") },
                    supportingContent = { Text("Extrai novos ZIPs concluídos em segundo plano. Mantém o original e pode usar mais espaço e bateria.") },
                    trailingContent = { SettingsSwitch(automaticZipEnabled, onCheckedChange = null, enabled = !busy) },
                    modifier = Modifier.toggleable(automaticZipEnabled, enabled = !busy, role = Role.Switch) { enabled ->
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
                    },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                )
                AdvancedRow("Pasta de extração de ZIP", zipTreeName ?: "Escolher ou autorizar uma pasta separada") {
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
                    AdvancedRow("Metas de tráfego HTTP (UTC)", detail) {
                        if (!busy) {
                            dailyTarget = (trafficTargets.dayBytes / 1_048_576L).toString()
                            monthlyTarget = (trafficTargets.monthBytes / 1_048_576L).toString()
                            activeTargetHold = runCatching { prefs.store.getBoolean(DOWNLOAD_HTTP_TARGET_HOLD_ACTIVE, false) }
                                .getOrDefault(false)
                            menu = "traffic-target"
                        }
                    }
                }
                if (group == "Vídeos e legendas") item(key = "streamOutputFormat") {
                    val format = remember(revision) { prefs.streamOutputFormat }
                    AdvancedRow("Formato de saída das transmissões", "${format.name} · Novos downloads HLS e DASH") {
                        menu = "stream-format"
                    }
                }
                controls.filter { it.flag != AdvancedDownloadFlag.DEFER_THERMAL || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q }
                    .forEach { item(key = it.flag.key) {
                    val checked = remember(revision) { prefs.enabled(it.flag) }
                    val enabled = it.flag != AdvancedDownloadFlag.KEEP_TS ||
                        remember(revision) { prefs.enabled(AdvancedDownloadFlag.CONVERT_TS) }
                    ListItem(headlineContent = { Text(it.title) }, supportingContent = { Text(it.detail) },
                        trailingContent = { SettingsSwitch(checked, onCheckedChange = null, enabled = enabled) },
                        modifier = Modifier.toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = { active ->
                            runCatching {
                                prefs.set(it.flag, active)
                                revision++
                                if (it.flag == AdvancedDownloadFlag.SCREEN) {
                                    var wrapper = context
                                    while (wrapper is ContextWrapper && wrapper !is Activity && wrapper.baseContext !== wrapper) wrapper = wrapper.baseContext
                                    (wrapper as? Activity)?.let(prefs::applyScreenPolicy)
                                }
                            }.onFailure { note = "O Android não conseguiu aplicar essa opção." }
                        }), colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background))
                } }
            }
            item {
                AdvancedRow("Adicionar novos links ao agendamento", if (remember(revision) { prefs.scheduleMinutes } > 0)
                    "Aguardar ${prefs.scheduleMinutes} min após adicionar" else "Começar normalmente") {
                    delayText = prefs.scheduleMinutes.toString(); menu = "delay"
                }
                AdvancedRow("Selecionar guias visíveis", remember(revision) { prefs.filters }.joinToString(", ") { it.label }) { menu = "visibility" }
                AdvancedRow("Remover sobras de arquivos", "Limpa apenas temporários já separados da transferência.") { menu = "cleanup" }
            }
        }
    }

    when (menu) {
        "stream-format" -> AlertDialog(onDismissRequest = { menu = "" },
            title = { Text("Formato de saída das transmissões") },
            text = {
                Column {
                    Text("Aplica-se a novas transmissões HLS e DASH. Arquivos diretos mantêm seu formato.")
                    StreamOutputFormat.entries.forEach { format ->
                        val selected = prefs.streamOutputFormat == format
                        ListItem(headlineContent = { Text(format.name) },
                            supportingContent = { Text(if (format == StreamOutputFormat.MP4)
                                "Ampla compatibilidade." else "Aceita mais tipos de áudio e legendas.") },
                            leadingContent = { RadioButton(selected, onClick = null) },
                            modifier = Modifier.clickable(role = Role.RadioButton) {
                                prefs.streamOutputFormat = format
                                revision++
                                menu = ""
                            })
                    }
                }
            },
            confirmButton = { TextButton(onClick = { menu = "" }) { Text("Fechar") } })
        "opener" -> AlertDialog(onDismissRequest = { menu = "" }, title = { Text("Aplicativo para abrir arquivos") },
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
        "hosts" -> AlertDialog(onDismissRequest = { menu = "" }, title = { Text("Hosts e filtros") },
            text = { Text("Importe domínios, um por linha, arquivos hosts ou regras de domínio no formato ||domínio^. O bloqueio não se aplica a páginas principais ou verificações essenciais.") },
            confirmButton = { TextButton(onClick = { menu = ""; importHosts.launch(arrayOf("text/*", "application/octet-stream")) }) { Text("Importar lista") } },
            dismissButton = {
                Row {
                    if (hostCount > 0) TextButton(onClick = { menu = "remove-hosts" }) { Text("Remover lista") }
                    TextButton(onClick = { menu = ""; onFilters() }) { Text("Filtros integrados") }
                }
            })
        "remove-hosts" -> AlertDialog(onDismissRequest = { menu = "" }, title = { Text("Remover lista importada?") },
            text = { Text("Os filtros integrados do ReiVex serão mantidos.") },
            dismissButton = { TextButton(onClick = { menu = "" }) { Text("Cancelar") } },
            confirmButton = { TextButton(onClick = {
                menu = ""
                task("Não foi possível remover a lista.") {
                    withContext(Dispatchers.IO) { BrowserCustomHosts.clear(context) }; hostCount = 0
                }
            }) { Text("Remover") } })
        "traffic-target" -> AlertDialog(onDismissRequest = { menu = "" },
            title = { Text("Metas de tráfego HTTP") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("A meta adia novos downloads HTTP medidos. A opção abaixo também pode adiar um fluxo direto cuja retomada já foi confirmada. Outras transferências podem continuar e ultrapassar a meta. Não é um limite geral de internet.")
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
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                            value = activeTargetHold, role = Role.Checkbox, onValueChange = { activeTargetHold = it },
                        ),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(activeTargetHold, onCheckedChange = null)
                        Text("Adiar HTTP retomável em andamento")
                    }
                    Text("Somente fluxo único com faixa confirmada, em armazenamento local. Não interrompe partes paralelas, transmissões ou outros protocolos.",
                        style = MaterialTheme.typography.bodySmall)

                }
            },
            confirmButton = {
                TextButton(enabled = !busy && (dailyTarget.toLongOrNull() ?: -1L) in 0..MAX_HTTP_TARGET_MIB &&
                    (monthlyTarget.toLongOrNull() ?: -1L) in 0..MAX_HTTP_TARGET_MIB, onClick = {
                    val day = dailyTarget.toLong().toString()
                    val month = monthlyTarget.toLong().toString()
                    val hold = activeTargetHold
                    menu = ""
                    task("Não foi possível aplicar as metas de tráfego.") {
                        withContext(Dispatchers.IO) {
                            check(prefs.store.edit().putString(DOWNLOAD_HTTP_TARGET_DAY_MIB, day)
                                .putString(DOWNLOAD_HTTP_TARGET_MONTH_MIB, month)
                                .putBoolean(DOWNLOAD_HTTP_TARGET_HOLD_ACTIVE, hold).commit())
                        }
                        revision++
                        DownloadScheduling.schedule(context, userInitiated = false, ensureSuccessor = true)
                    }
                }) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = { menu = "" }) { Text("Cancelar") } })
        "delay" -> AlertDialog(onDismissRequest = { menu = "" }, title = { Text("Agendar novos links") },
            text = {
                OutlinedTextField(delayText, { delayText = it.filter(Char::isDigit).take(4) }, singleLine = true,
                    label = { Text("Minutos de espera (0 = desativado)") })
            },
            confirmButton = { TextButton(enabled = (delayText.toIntOrNull() ?: -1) in 0..1440, onClick = {
                prefs.scheduleMinutes = delayText.toInt(); revision++; menu = ""
            }) { Text("Salvar") } },
            dismissButton = { TextButton(onClick = { menu = "" }) { Text("Cancelar") } })
        "visibility" -> AlertDialog(onDismissRequest = { menu = "" }, title = { Text("Guias visíveis em Downloads") },
            text = {
                Column {
                    AdvancedDownloadFilter.entries.forEach { filter ->
                        val selected = remember(revision) { prefs.filters }
                        val checked = filter in selected
                        ListItem(headlineContent = { Text(filter.label) },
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
        "cleanup" -> AlertDialog(onDismissRequest = { menu = "" }, title = { Text("Remover sobras?") },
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

@Composable private fun AdvancedRow(title: String, detail: String, action: () -> Unit) {
    ListItem(headlineContent = { Text(title) }, supportingContent = { Text(detail) },
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = action),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background))
}
