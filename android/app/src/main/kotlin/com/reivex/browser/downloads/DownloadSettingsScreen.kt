package com.reivex.browser.downloads

import com.reivex.browser.ui.theme.LocalReiVexLegacyBrowserChrome
import com.reivex.browser.settings.SettingsIconToggleRow
import com.reivex.browser.settings.SettingsActionRow
import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.reivex.browser.settings.ReiVexSettingsStyle
import com.reivex.browser.settings.SettingsHeader
import com.reivex.browser.settings.SettingsSectionLabel
import com.reivex.browser.settings.SettingsSwitch
import com.reivex.browser.ui.components.VexChoiceSheet
import kotlinx.coroutines.*
import org.json.JSONObject

internal enum class DownloadSettingsPage(val title: String, val summary: String) {
    TRANSFERS("Fila e transferências", "Arquivos simultâneos, conexões por arquivo e novas tentativas."),
    NETWORK("Rede e limites", "Restrições de rede e limites de velocidade total ou por conexão."),
    DESTINATION("Pasta e categorias", "Destino, categorias e regras de nome."),
    LINK_PROFILE("Autenticação por link", "Usuário, senha, cookies e Referer para um endereço específico."),
    BROWSER_APPEARANCE("Visualização de sites", "Modo para computador e tamanho de texto."),
    BROWSER("Bloqueio de anúncios", "Nível de proteção e atualização das listas do navegador."),
}

/** Entry from the browser's own menu; download preferences live in central Settings. */
@Composable
fun DownloadSettingsScreen(onBack: () -> Unit) {
    ReiVexSettingsStyle {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            DownloadSettingsScreen(DownloadSettingsPage.BROWSER, onBack)
        }
    }
}

@Composable
internal fun DownloadSettingsScreen(page: DownloadSettingsPage, onBack: () -> Unit) {
    when (page) {
        DownloadSettingsPage.TRANSFERS, DownloadSettingsPage.NETWORK -> TransferSettings(page, onBack)
        DownloadSettingsPage.DESTINATION -> DestinationSettings(onBack)
        DownloadSettingsPage.LINK_PROFILE -> LinkProfileSettings(onBack)
        DownloadSettingsPage.BROWSER -> BrowserFilterSettings(onBack)
        DownloadSettingsPage.BROWSER_APPEARANCE -> BrowserAppearanceSettings(onBack)
    }
}

@Composable
private fun DownloadSettingsLayout(
    page: DownloadSettingsPage,
    onBack: () -> Unit,
    busy: Boolean = false,
    error: String? = null,
    title: String = page.title,
    subtitle: String = page.summary,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader(title, subtitle, onBack)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(
            Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            content()
        }
    }
}

private data class DownloadChoice(
    val name: String,
    val explanation: String,
    val icon: ImageVector,
    val key: String,
    val default: String,
    val choices: List<Pair<String, String>>,
) {
    fun label(value: String): String = choices.firstOrNull { it.first == value }?.second ?: value
}

private val parallelOption = DownloadChoice(
    "Downloads simultâneos", "Limita quantos arquivos podem baixar ao mesmo tempo. Não muda as conexões usadas por cada arquivo.",
    Icons.Filled.Queue, "downloads.parallel", "2", (1..MAX_QUEUE_SIMULTANEOUS).map { it.toString() to if (it == 1) "1 arquivo" else "$it arquivos" },
)
private val retriesOption = DownloadChoice(
    "Novas tentativas automáticas", "Vale só para falhas temporárias. Retomar manualmente reinicia a contagem.",
    Icons.Filled.Refresh, DOWNLOAD_RETRY_LIMIT, "0",
    listOf("0" to "Sem limite", "3" to "3 tentativas", "5" to "5 tentativas", "10" to "10 tentativas"),
)
private val retryDelayOption = DownloadChoice(
    "Espera mínima entre tentativas", "Vale só para falhas temporárias. Se o servidor pedir uma espera maior, ela será respeitada.",
    Icons.Filled.Schedule, DOWNLOAD_RETRY_MINIMUM_SECONDS, "0",
    DOWNLOAD_RETRY_INTERVALS_SECONDS.map { seconds ->
        seconds.toString() to when {
            seconds==0 -> "Automática"
            seconds<60 -> "$seconds segundos"
            seconds==60 -> "1 minuto"
            else -> "${seconds/60} minutos"
        }
    },
)
private val connectionsOption = DownloadChoice(
    "Conexões por arquivo HTTP", "Limita quantas faixas de um arquivo HTTP baixam em paralelo; cada arquivo tem seu próprio limite, mesmo quando vários downloads usam o mesmo servidor. O ReiVex usa uma conexão quando não pode segmentar com segurança. Vale a partir do próximo início ou retomada.",
    Icons.Filled.CallSplit, "downloads.connections", "4", downloadConnectionChoices.map {
        it.toString() to if (it == 1) "1 conexão" else "Até $it conexões"
    },
)
private val partSizeOption = DownloadChoice(
    "Tamanho das partes HTTP",
    "Partes maiores podem ajudar em redes com maior demora por requisição, mas usam mais memória. O teto de 16 MiB por onda reduz o máximo para 512 KiB com 32 conexões. Com limite de velocidade, 1 MiB é o tamanho solicitado antes desse ajuste. Vale no próximo início ou retomada.",
    Icons.Filled.CallSplit, DOWNLOAD_HTTP_PART_MIB, "1",
    downloadHttpPartChoices.map { it to if (it == "1") "1 MiB (padrão)" else "Até $it MiB" },
)
private val executionMethodOption = DownloadChoice(
    "Método de transferência HTTP",
    "Clássico baixa em rodadas; Inteligente reaproveita vagas mantendo a gravação em ordem. Turbo ajusta a próxima rodada em HTTP direto compatível. Nenhum ignora limites de velocidade, servidor ou memória.",
    Icons.Filled.Speed, DOWNLOAD_HTTP_EXECUTION, DownloadHttpExecution.EXISTING.name,
    listOf(DownloadHttpExecution.EXISTING.name to "Configuração atual (padrão)",
        DownloadHttpExecution.CLASSIC.name to "Clássico", DownloadHttpExecution.SMART.name to "Inteligente",
        DownloadHttpExecution.TURBO.name to "Turbo adaptativo"),
)
private val minimumPartOption = DownloadChoice(
    "Tamanho mínimo por parte",
    "Reduz conexões se o motor precisar para respeitar o limite de memória. A última parte pode ser menor. Não altera as partes solicitadas pelo player.",
    Icons.Filled.Memory, DOWNLOAD_HTTP_MIN_PART_KIB, "0",
    downloadHttpMinPartChoices.zip(listOf("Automático (padrão)", "512 KiB", "1 MiB", "2 MiB", "4 MiB")),
)
private val minimumSplitOption = DownloadChoice(
    "Tamanho mínimo para dividir",
    "Arquivos HTTP menores usam uma conexão para evitar requisições extras. Acima do limite, a divisão só começa se o servidor confirmar suporte a faixas.",
    Icons.Filled.CallSplit, DOWNLOAD_MINIMUM_SPLIT_MIB, "4",
    downloadMinimumSplitChoices.map { it to if (it == "4") "4 MiB (padrão)" else "$it MiB" },
)
private val bufferOption = DownloadChoice(
    "Buffer da conexão única", "Área de leitura por transferência HTTP em conexão única. Valores maiores podem reduzir operações de E/S, mas usam mais memória e não garantem mais velocidade.",
    Icons.Filled.Memory, "downloads.buffer_kb", "256", listOf(64, 128, 256, 512).map { it.toString() to "$it KiB" },
)
private val speedOption = DownloadChoice(
    "Limite de velocidade total", "É compartilhado entre os downloads ativos compatíveis: HTTP direto, segmentado e HLS. Não é um limite separado por arquivo e não se aplica à conversão adaptativa do Android.",
    Icons.Filled.Speed, DOWNLOAD_GLOBAL_RATE, "0",
    listOf(
        "0" to "Máximo · sem limite",
        "256" to "256 KiB/s",
        "512" to "Econômico · 512 KiB/s",
        "1024" to "1.024 KiB/s",
        "2048" to "Equilibrado · 2.048 KiB/s",
        "4096" to "4.096 KiB/s",
    ),
)
private val backgroundSpeedOption = DownloadChoice(
    "Limite de velocidade em segundo plano",
    "Limita os downloads quando o ReiVex está em segundo plano. O menor valor entre este limite e o limite total configurado será aplicado.",
    Icons.Filled.Speed, DOWNLOAD_BACKGROUND_RATE, "1024",
    listOf("256" to "256 KiB/s", "512" to "512 KiB/s", "1024" to "1.024 KiB/s", "2048" to "2.048 KiB/s", "4096" to "4.096 KiB/s"),
)
private val hostConnectionOption = DownloadChoice(
    "Conexões HTTP por servidor",
    "Limita as respostas HTTP diretas e por partes que o ReiVex mantém abertas por host, contando todos os downloads ativos. Não limita sondagens, HLS, DASH ou torrents. Mudanças valem quando não houver mais downloads ativos.",
    Icons.Filled.Speed, DOWNLOAD_MAX_CONNECTIONS_PER_HOST, "0",
    downloadHostConnectionChoices.map { it.toString() to if (it == 0) "Sem limite adicional" else "$it" },
)
private val networkSpeedChoices = downloadableItemRates.map {
    it.toString() to if (it == 0) "Sem limite adicional" else "$it KiB/s"
}
private val wifiSpeedOption = DownloadChoice(
    "Limite de velocidade no Wi-Fi", "Limite compartilhado dos downloads HTTP quando o Android informa Wi-Fi ativo.",
    Icons.Filled.Speed, DOWNLOAD_WIFI_RATE, "0", networkSpeedChoices,
)
private val cellularSpeedOption = DownloadChoice(
    "Limite de velocidade nos dados móveis", "Limite compartilhado dos downloads HTTP quando o Android informa rede móvel ativa.",
    Icons.Filled.Speed, DOWNLOAD_CELLULAR_RATE, "0", networkSpeedChoices,
)
private val cellularFileSizeOption = DownloadChoice(
    "Tamanho máximo por arquivo nos dados móveis",
    "Vale para HTTP direto, transmissões HLS/DASH e arquivos selecionados por torrent. Acima do limite ou sem tamanho confirmado, " +
        "aguarda Wi-Fi ou Ethernet. VPN de rede desconhecida recebe a mesma proteção.",
    Icons.Filled.DataUsage, DOWNLOAD_MOBILE_FILE_LIMIT, "0",
    downloadMobileFileLimitChoices.map { it.toString() to if (it == 0) "Sem limite de tamanho" else "$it MiB" },
)
private val batteryThresholdOption = DownloadChoice(
    "Nível mínimo de bateria", "Ao atingir esse nível ou ligar o carregador, a fila pode retomar os downloads.",
    Icons.Filled.BatteryAlert, DOWNLOAD_BATTERY_THRESHOLD, DOWNLOAD_LOW_BATTERY_PERCENT.toString(),
    downloadBatteryThresholds.map { it.toString() to "$it%" },
)
private val connectionScopeOption = DownloadChoice(
    "Rede das transferências HTTP", "Configure as duas redes separadamente, sem enfraquecer exigências de segurança, bateria ou rede sem medição.",
    Icons.Filled.Wifi, DOWNLOAD_NETWORK_SCOPE, "LEGACY",
    listOf("LEGACY" to "Configuração anterior", "WIFI" to "Somente Wi-Fi", "CELLULAR" to "Somente dados móveis", "BOTH" to "Wi-Fi e dados móveis"),
)
private fun networkProfileChoices(wifi: Boolean): List<DownloadChoice> {
    val label = if (wifi) "Wi-Fi" else "dados móveis"
    val fallback = listOf("" to "Usar padrão geral")
    val suffix = "Só quando o Android identifica $label e um perfil está selecionado."
    return listOf(
        DownloadChoice("Conexões por arquivo · $label", suffix, Icons.Filled.CallSplit,
            if (wifi) DOWNLOAD_WIFI_PARTS else DOWNLOAD_CELLULAR_PARTS, "", fallback +
                downloadConnectionChoices.map { it.toString() to "Até $it" }),
        DownloadChoice("Tamanho das partes · $label", suffix, Icons.Filled.Memory,
            if (wifi) DOWNLOAD_WIFI_PART_SIZE else DOWNLOAD_CELLULAR_PART_SIZE, "", fallback +
                downloadHttpPartChoices.map { it to "$it MiB" }),
        DownloadChoice("Downloads simultâneos · $label", suffix, Icons.Filled.Queue,
            if (wifi) DOWNLOAD_WIFI_PARALLEL else DOWNLOAD_CELLULAR_PARALLEL, "", fallback +
                (1..MAX_QUEUE_SIMULTANEOUS).map { it.toString() to "$it" }),
        DownloadChoice("Retentativas · $label", suffix, Icons.Filled.Refresh,
            if (wifi) DOWNLOAD_WIFI_RETRIES else DOWNLOAD_CELLULAR_RETRIES, "", fallback +
                listOf("0" to "Sem limite", "3" to "3", "5" to "5", "10" to "10")),
    )
}
private val wifiProfileChoices = networkProfileChoices(true)
private val cellularProfileChoices = networkProfileChoices(false)
private val networkChoices = listOf(connectionScopeOption, speedOption, wifiSpeedOption, cellularSpeedOption, backgroundSpeedOption,
    hostConnectionOption, batteryThresholdOption, cellularFileSizeOption) + wifiProfileChoices + cellularProfileChoices
private enum class TransferSection(
    val title: String,
    val summary: String,
    val options: List<DownloadChoice>,
) {
    CONNECTIONS("Conexões avançadas", "Conexões por arquivo HTTP e uso de memória.",
        listOf(executionMethodOption, connectionsOption)),
    RETRIES("Novas tentativas", "Limite e intervalo para falhas temporárias.",
        listOf(retriesOption, retryDelayOption)),
}
private val queuePlacementOption = DownloadChoice(
    "Posição de novos downloads",
    "Na mesma prioridade, insere os novos links no topo ou no final da fila. Não muda as tarefas já registradas.",
    Icons.Filled.Queue, DOWNLOAD_NEW_QUEUE_PLACEMENT, "BOTTOM",
    listOf("BOTTOM" to "No final (padrão)", "TOP" to "No topo"),
)
private val transferChoices = listOf(parallelOption, queuePlacementOption) + TransferSection.entries.flatMap { it.options }
private const val UNMETERED_ONLY = "downloads.wifi_only"

private val speedPresets = listOf(
    "Sem limite" to mapOf(DOWNLOAD_NETWORK_SCOPE to "LEGACY", DOWNLOAD_WIFI_TRANSPORT_ONLY to "false", UNMETERED_ONLY to "false", DOWNLOAD_GLOBAL_RATE to "0", DOWNLOAD_WIFI_RATE to "0", DOWNLOAD_CELLULAR_RATE to "0", DOWNLOAD_BACKGROUND_RATE_ENABLED to "false"),
    "Econômico" to mapOf(DOWNLOAD_NETWORK_SCOPE to "LEGACY", DOWNLOAD_WIFI_TRANSPORT_ONLY to "false", UNMETERED_ONLY to "false", DOWNLOAD_GLOBAL_RATE to "512", DOWNLOAD_WIFI_RATE to "0", DOWNLOAD_CELLULAR_RATE to "256", DOWNLOAD_BACKGROUND_RATE_ENABLED to "true", DOWNLOAD_BACKGROUND_RATE to "256"),
    "Só Wi-Fi" to mapOf(DOWNLOAD_NETWORK_SCOPE to "LEGACY", DOWNLOAD_WIFI_TRANSPORT_ONLY to "true", UNMETERED_ONLY to "false", DOWNLOAD_GLOBAL_RATE to "0", DOWNLOAD_WIFI_RATE to "0", DOWNLOAD_CELLULAR_RATE to "0", DOWNLOAD_BACKGROUND_RATE_ENABLED to "false"),
)

@Composable
private fun TransferSettings(page: DownloadSettingsPage, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val prefs = remember(app) { ReiVexPreferences(app) }
    val scope = rememberCoroutineScope()
    val network = page == DownloadSettingsPage.NETWORK
    val options = if (network) networkChoices else transferChoices
    var values by remember(page) { mutableStateOf(emptyMap<String, String>()) }
    var selected by remember(page) { mutableStateOf<DownloadChoice?>(null) }
    var loading by remember(page) { mutableStateOf(true) }
    var saving by remember(page) { mutableStateOf(false) }
    var wifiOnly by remember(page) { mutableStateOf(false) }
    var unmetered by remember(page) { mutableStateOf(false) }
    var chargingOnly by remember(page) { mutableStateOf(false) }
    var pauseOnLowBattery by remember(page) { mutableStateOf(false) }
    var requireVpn by remember(page) { mutableStateOf(false) }
    var backgroundCapEnabled by remember(page) { mutableStateOf(false) }
    var domainRules by remember(page) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var domainHostInput by remember(page) { mutableStateOf("") }
    var domainRateInput by remember(page) { mutableStateOf("256") }
    var domainRulesError by remember(page) { mutableStateOf<String?>(null) }
    var failure by remember(page) { mutableStateOf<String?>(null) }

    LaunchedEffect(prefs, page) {
        try {
            values = withContext(Dispatchers.IO) { options.associate { it.key to prefs.getPreference(it.key, it.default) } }
            if (network) {
                wifiOnly = prefs.getPreference(DOWNLOAD_WIFI_TRANSPORT_ONLY, "false") == "true"
                unmetered = prefs.getPreference(UNMETERED_ONLY, "false") == "true"
                chargingOnly = prefs.getPreference(DOWNLOAD_CHARGING_ONLY, "false") == "true"
                pauseOnLowBattery = prefs.getPreference(DOWNLOAD_PAUSE_LOW_BATTERY, "false") == "true"
                requireVpn = prefs.getPreference(DOWNLOAD_REQUIRE_VPN, "false") == "true"
                backgroundCapEnabled = prefs.getPreference(DOWNLOAD_BACKGROUND_RATE_ENABLED, "false") == "true"
                val rawDomainRules = prefs.getPreference(DOWNLOAD_DOMAIN_RATE_RULES, "")
                domainRules = DownloadDomainRatePolicy.parse(rawDomainRules).orEmpty()
                if (DownloadDomainRatePolicy.parse(rawDomainRules) == null)
                    domainRulesError = "As regras salvas não são válidas; a fila continua usando os limites total e por arquivo."
                else domainRulesError = null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = "Não foi possível carregar as preferências."
        } finally { loading = false }
    }

    fun save(key: String, value: String) {
        if (loading || saving) return
        val changesConditions = key in setOf(
            DOWNLOAD_NETWORK_SCOPE, UNMETERED_ONLY, DOWNLOAD_CHARGING_ONLY, DOWNLOAD_WIFI_TRANSPORT_ONLY,
            DOWNLOAD_PAUSE_LOW_BATTERY, DOWNLOAD_REQUIRE_VPN,
        )
        saving = true
        failure = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val reconfigured = withContext(NonCancellable + Dispatchers.IO) {
                    prefs.setPreference(key, value)
                    if (changesConditions || key == DOWNLOAD_MOBILE_FILE_LIMIT || key == DOWNLOAD_BATTERY_THRESHOLD && pauseOnLowBattery) {
                        try {
                            if (changesConditions) DownloadScheduling.reconfigure(app)
                            else DownloadScheduling.schedule(app, userInitiated = false, ensureSuccessor = key == DOWNLOAD_MOBILE_FILE_LIMIT)
                            true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                    } else true
                }
                when (key) {
                    DOWNLOAD_WIFI_TRANSPORT_ONLY -> wifiOnly = value == "true"
                    UNMETERED_ONLY -> unmetered = value == "true"
                    DOWNLOAD_CHARGING_ONLY -> chargingOnly = value == "true"
                    DOWNLOAD_PAUSE_LOW_BATTERY -> pauseOnLowBattery = value == "true"
                    DOWNLOAD_REQUIRE_VPN -> requireVpn = value == "true"
                    DOWNLOAD_BACKGROUND_RATE_ENABLED -> backgroundCapEnabled = value == "true"
                    else -> values = values + (key to value)
                }
                if (!reconfigured) failure = "Preferência salva. Abra Downloads para verificar a fila."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = "Não foi possível salvar a preferência."
            } finally { saving = false }
        }
    }

    fun saveDomainRules(next: Map<String, Int>) {
        val encoded = DownloadDomainRatePolicy.encode(next)
        if (encoded == null || loading || saving) {
            domainRulesError = "Confira até ${DownloadDomainRatePolicy.MAX_RULES} domínios exatos e os limites disponíveis."
            return
        }
        saving = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable + Dispatchers.IO) {
                    prefs.setPreference(DOWNLOAD_DOMAIN_RATE_RULES, encoded)
                }
                domainRules = DownloadDomainRatePolicy.parse(encoded).orEmpty()
                domainRulesError = null
                failure = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                domainRulesError = "Não foi possível salvar o limite por domínio."
            } finally { saving = false }
        }
    }

    fun savePreset(preset: Map<String, String>) {
        if (loading || saving) return
        saving = true; failure = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val reconfigured = withContext(NonCancellable + Dispatchers.IO) {
                    prefs.setPreferences(preset)
                    try { DownloadScheduling.reconfigure(app); true }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { false }
                }
                values = values + preset
                wifiOnly = preset[DOWNLOAD_WIFI_TRANSPORT_ONLY] == "true"
                unmetered = preset[UNMETERED_ONLY] == "true"
                backgroundCapEnabled = preset[DOWNLOAD_BACKGROUND_RATE_ENABLED] == "true"
                if (!reconfigured) failure = "Preferência salva. Abra Downloads para verificar a fila."
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failure = "Não foi possível salvar a preferência." }
            finally { saving = false }
        }
    }

    val enabled = !loading && !saving
    fun back() { if (!saving) onBack() }
    BackHandler(enabled = saving) { }
    DownloadSettingsLayout(page, ::back, !enabled, failure) {
        when {
            network -> {
                SettingsSectionLabel("Modo rápido")
                speedPresets.forEach { (label, preset) ->
                    OutlinedButton(enabled = enabled, onClick = { savePreset(preset) }) { Text(label) }
                }
                Text("Ajusta os limites gerais abaixo. Limites por arquivo, fila, domínio e torrent continuam valendo; perfis por rede voltam ao padrão geral.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SettingsSectionLabel("Rede")
                DownloadSettingRow(connectionScopeOption, values[connectionScopeOption.key], enabled) {
                    selected = connectionScopeOption
                }
                if (DownloadConnectionScope.read(values[connectionScopeOption.key]) == DownloadConnectionScope.LEGACY)
                    DownloadConditionSwitch(
                    title = "Somente Wi-Fi",
                    explanation = "A fila de links aguarda até a rede ativa usar Wi-Fi. Torrents mantêm as próprias regras de conexão.",
                    icon = Icons.Filled.Wifi,
                    checked = wifiOnly,
                    enabled = enabled,
                ) { save(DOWNLOAD_WIFI_TRANSPORT_ONLY, it.toString()) }
                DownloadConditionSwitch(
                    title = "Somente redes sem medição",
                    explanation = "Usa apenas conexões que o Android classifique como sem medição. Inclui Wi-Fi e outras redes que atendam a essa condição.",
                    icon = Icons.Filled.Wifi,
                    checked = unmetered,
                    enabled = enabled,
                ) { save(UNMETERED_ONLY, it.toString()) }
                DownloadConditionSwitch(
                    title = "Exigir VPN ativa",
                    explanation = "Só inicia se o Android informar uma VPN ativa. Isso não confirma o roteamento do app em VPNs com split tunneling.",
                    icon = Icons.Filled.VpnKey,
                    checked = requireVpn,
                    enabled = enabled,
                ) { save(DOWNLOAD_REQUIRE_VPN, it.toString()) }
                if (DownloadConnectionScope.read(values[connectionScopeOption.key]) == DownloadConnectionScope.CELLULAR && unmetered) {
                    Text("Dados móveis tarifados continuarão bloqueados por ‘Somente redes sem medição’. Nenhuma proteção é desativada automaticamente.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SettingsSectionLabel("Bateria")
                DownloadConditionSwitch(
                    title = "Somente ao carregar",
                    explanation = "A fila espera até o Android indicar que o dispositivo está carregando.",
                    icon = Icons.Filled.BatteryChargingFull,
                    checked = chargingOnly,
                    enabled = enabled,
                ) { save(DOWNLOAD_CHARGING_ONLY, it.toString()) }
                DownloadConditionSwitch(
                    title = "Pausar com bateria baixa",
                    explanation = "Pausa abaixo do nível escolhido. Enquanto carrega, não bloqueia por bateria baixa.",
                    icon = Icons.Filled.BatteryAlert,
                    checked = pauseOnLowBattery,
                    enabled = enabled,
                ) { save(DOWNLOAD_PAUSE_LOW_BATTERY, it.toString()) }
                DownloadSettingRow(batteryThresholdOption, values[batteryThresholdOption.key], enabled && pauseOnLowBattery) {
                    selected = batteryThresholdOption
                }
                SettingsSectionLabel("Velocidade compartilhada")
                DownloadSettingRow(speedOption, values[speedOption.key], enabled) { selected = speedOption }
                SettingsSectionLabel("Velocidade por tipo de rede")
                DownloadSettingRow(wifiSpeedOption, values[wifiSpeedOption.key], enabled) { selected = wifiSpeedOption }
                DownloadSettingRow(cellularSpeedOption, values[cellularSpeedOption.key], enabled) { selected = cellularSpeedOption }
                Text("Vale o menor limite ativo. Quando o Android não consegue identificar o tipo de rede, como em algumas VPNs, vale o menor limite configurado para Wi-Fi ou dados móveis.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val scopeMode = DownloadConnectionScope.read(values[connectionScopeOption.key])
                if (scopeMode in setOf(DownloadConnectionScope.BOTH, DownloadConnectionScope.WIFI)) {
                    SettingsSectionLabel("Perfil Wi-Fi")
                    wifiProfileChoices.forEach { choice ->
                        DownloadSettingRow(choice, values[choice.key], enabled) { selected = choice }
                    }
                }
                if (scopeMode in setOf(DownloadConnectionScope.BOTH, DownloadConnectionScope.CELLULAR)) {
                    SettingsSectionLabel("Perfil dados móveis")
                    cellularProfileChoices.forEach { choice ->
                        DownloadSettingRow(choice, values[choice.key], enabled) { selected = choice }
                    }
                }
                DownloadSettingRow(cellularFileSizeOption, values[cellularFileSizeOption.key], enabled) {
                    selected = cellularFileSizeOption
                }
                SettingsSectionLabel("Quando o ReiVex está em segundo plano")
                DownloadConditionSwitch(
                    title = "Limitar velocidade quando o ReiVex está em segundo plano",
                    explanation = "Usa o limite escolhido abaixo enquanto nenhuma atividade do ReiVex estiver visível. O limite total configurado continua salvo e também será respeitado.",
                    icon = Icons.Filled.Speed,
                    checked = backgroundCapEnabled,
                    enabled = enabled,
                ) { save(DOWNLOAD_BACKGROUND_RATE_ENABLED, it.toString()) }
                DownloadSettingRow(backgroundSpeedOption, values[backgroundSpeedOption.key], enabled && backgroundCapEnabled) {
                    selected = backgroundSpeedOption
                }
                SettingsSectionLabel("Servidores")
                DownloadSettingRow(hostConnectionOption, values[hostConnectionOption.key], enabled) {
                    selected = hostConnectionOption
                }
                SettingsSectionLabel("Limite por domínio exato")
                Text("Vale para o corpo de arquivos HTTP diretos. O limite total e o limite do arquivo ainda prevalecem. Em redirecionamentos, aplica os limites de todos os domínios atravessados; não altera as novas tentativas.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = domainHostInput,
                    onValueChange = { domainHostInput = it.take(253) },
                    label = { Text("Domínio exato") },
                    supportingText = { Text("Ex.: downloads.example.org. Sem protocolo, caminho, porta ou curinga.") },
                    singleLine = true,
                    enabled = enabled,
                )
                OutlinedTextField(
                    value = domainRateInput,
                    onValueChange = { domainRateInput = it.take(4).filter { char -> char in '0'..'9' } },
                    label = { Text("Limite em KiB/s") },
                    supportingText = { Text("Opções: ${downloadDomainRateChoicesKiB.joinToString(", ")} KiB/s") },
                    singleLine = true,
                    enabled = enabled,
                )
                Button(onClick = {
                    val host = DownloadDomainRatePolicy.canonicalHost(domainHostInput)
                    val rate = domainRateInput.toIntOrNull()?.takeIf { it in downloadDomainRateChoicesKiB }
                    if (host == null || rate == null) {
                        domainRulesError = "Informe um domínio válido e um limite disponível."
                    } else if (host !in domainRules && domainRules.size >= DownloadDomainRatePolicy.MAX_RULES) {
                        domainRulesError = "Você já tem ${DownloadDomainRatePolicy.MAX_RULES} regras."
                    } else {
                        saveDomainRules(domainRules + (host to rate))
                    }
                }, enabled = enabled && domainHostInput.isNotBlank()) { Text("Adicionar ou atualizar") }
                domainRulesError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (domainRules.isEmpty()) Text("Nenhum limite por domínio configurado.", style = MaterialTheme.typography.bodySmall)
                domainRules.toSortedMap().forEach { (host, rate) ->
                    ListItem(
                        headlineContent = { Text(host) },
                        supportingContent = { Text("Até $rate KiB/s quando este domínio participa do download direto") },
                        trailingContent = {
                            TextButton(onClick = { saveDomainRules(domainRules - host) }, enabled = enabled) { Text("Remover") }
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.clip(RoundedCornerShape(16.dp)),
                    )
                }
                Text("As regras são locais e não guardam URLs. Alterações entram em vigor quando não houver mais downloads ativos.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> {
                SettingsSectionLabel("Fila de downloads")
                DownloadSettingRow(parallelOption, values[parallelOption.key], enabled) { selected = parallelOption }
                DownloadSettingRow(queuePlacementOption, values[queuePlacementOption.key], enabled) { selected = queuePlacementOption }
                DownloadServiceControlsSettings()
                TransferSection.entries.forEach { section ->
                    SettingsSectionLabel(section.title, section.summary)
                    section.options.forEach { option ->
                        DownloadSettingRow(option, values[option.key], enabled) { selected = option }
                    }
                }
            }
        }
    }
    selected?.let { option ->
        VexChoiceSheet(option.name, onDismiss = { selected = null }, description = option.explanation) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                option.choices.forEach { (id, label) ->
                    val active = (values[option.key] ?: option.default) == id
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = active, role = Role.RadioButton, enabled = enabled) {
                                selected = null
                                if (!active) save(option.key, id)
                            },
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = active, onClick = null)
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadConditionSwitch(
    title: String,
    explanation: String,
    icon: ImageVector,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    if (false) {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = { Text(explanation) },
            leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.onSurface) },
            trailingContent = { SettingsSwitch(checked = checked, onCheckedChange = null, enabled = enabled) },
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).toggleable(
                value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange,
            ),
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        )
        return
    }
    SettingsIconToggleRow(title, explanation, checked, enabled, icon, onChange)
}

@Composable
private fun DownloadSettingRow(value: DownloadChoice, current: String?, enabled: Boolean, onClick: () -> Unit) {
    if (false) {
        ListItem(
            headlineContent = { Text(value.name) },
            supportingContent = {
                current?.let { Text(value.label(it), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    ?: Text("Valor ainda não carregado")
            },
            leadingContent = { Icon(value.icon, null, tint = MaterialTheme.colorScheme.onSurface) },
            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurface) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        )
        return
    }
    SettingsActionRow(value.name, current?.let(value::label) ?: "Valor ainda não carregado",
        enabled = enabled, icon = value.icon, onClick = onClick)
}

@Composable
private fun DestinationSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val prefs = remember(app) { ReiVexPreferences(app) }
    var value by remember { mutableStateOf("") }
    var name by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var changing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showFolderRules by remember { mutableStateOf(false) }
    var showNamingRules by remember { mutableStateOf(false) }
    var showCategories by remember { mutableStateOf(false) }
    val advanced = remember(app) { DownloadAdvancedPreferences(app) }
    var categoryFolders by remember { mutableStateOf(advanced.enabled(AdvancedDownloadFlag.CATEGORY_FOLDERS)) }
    if (showFolderRules) DownloadFolderRuleSettings(app, onDismiss = { showFolderRules = false })
    if (showNamingRules) DownloadNamingRuleSettings(onDismiss = { showNamingRules = false })

    LaunchedEffect(app) {
        try {
            value = prefs.getPreference(DOWNLOAD_DEFAULT_DESTINATION, "")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Não foi possível carregar a pasta configurada."
        } finally { loading = false }
    }
    LaunchedEffect(value) {
        if (value.isBlank()) {
            name = null
        } else {
            name = withContext(Dispatchers.IO) { downloadTreeName(app, value) }
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch(start = CoroutineStart.UNDISPATCHED) {
            changing = true
            error = null
            try {
                val folder = uri.toString()
                withContext(NonCancellable + Dispatchers.IO) {
                    persistDownloadTree(app, uri)
                    prefs.setPreference(DOWNLOAD_DEFAULT_DESTINATION, folder)
                }
                value = folder
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível salvar essa pasta. Escolha uma pasta gravável."
            } finally { changing = false }
        }
    }

    if (showCategories) { DownloadCustomCategorySettings { showCategories = false }; return }
    DownloadSettingsLayout(DownloadSettingsPage.DESTINATION, onBack, loading || changing, error) {
        SettingsSectionLabel(
            "Pasta atual",
            when {
                loading -> "Carregando…"
                value.isBlank() -> "Downloads/ReiVex"
                else -> name ?: "Pasta selecionada"
            },
        )
        Text(
            "Esta pasta será sugerida só para novos downloads. Mudar a pasta não move arquivos existentes.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            enabled = !loading && !changing,
            onClick = {
                try { folderPicker.launch(selectedDownloadTree(app, value)) }
                catch (_: ActivityNotFoundException) { error = "O seletor de pastas do Android não está disponível." }
            },
        ) {
            Icon(Icons.Filled.FolderOpen, null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.width(8.dp))
            Text("Escolher pasta padrão")
        }
        SettingsSectionLabel("Organização automática")
        OutlinedButton(enabled = !loading && !changing, onClick = { showFolderRules = true }) {
            Text("Regras de pasta")
        }
        OutlinedButton(onClick = { showNamingRules = true }) {
            Text("Regras de nome")
        }
        OutlinedButton(enabled = !loading && !changing, onClick = { showCategories = true }) { Text("Categorias") }
        DownloadConditionSwitch(
            title = "Organizar arquivos em pastas por tipo",
            explanation = "Cria subpastas por categoria para novos downloads na pasta padrão do Android.",
            icon = Icons.Filled.Folder, checked = categoryFolders, enabled = !loading && !changing,
        ) { categoryFolders = it; advanced.set(AdvancedDownloadFlag.CATEGORY_FOLDERS, it) }
        if (value.isNotBlank()) TextButton(
            enabled = !loading && !changing,
            onClick = {
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    changing = true
                    error = null
                    try {
                        withContext(NonCancellable + Dispatchers.IO) { prefs.setPreference(DOWNLOAD_DEFAULT_DESTINATION, "") }
                        value = ""
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = "Não foi possível restaurar a pasta padrão."
                    } finally { changing = false }
                }
            },
        ) { Text("Usar Downloads/ReiVex") }
    }
}

private val adLevels = listOf(
    Triple("off", "Desativado", "Não bloqueia anúncios com as listas do ReiVex."),
    Triple("balanced", "Equilibrado (padrão)", "Bloqueia anúncios e banners, priorizando a compatibilidade com os sites."),
    Triple("advanced", "Avançado", "Acrescenta regras contra rastreamento e outros incômodos. Alguns sites podem ser afetados."),
)

@Composable
private fun BrowserFilterSettings(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val prefs = remember(app) { ReiVexPreferences(app) }
    var mode by remember { mutableStateOf("balanced") }
    var status by remember { mutableStateOf(BrowserAdBlock.status) }
    var loaded by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(app) {
        try {
            mode = prefs.getPreference("browser.ad_mode", "balanced")
            loaded = true
            status = BrowserAdBlock.prepare(app)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Não foi possível carregar os filtros."
        } finally { refreshing = false }
    }

    // The browser checks the effective ad mode when it resumes. Let the
    // preference write finish first so that a rapid Back can't race that check.
    BackHandler(enabled = saving) { }
    val legacy = false
    DownloadSettingsLayout(DownloadSettingsPage.BROWSER, { if (!saving) onBack() }, saving || refreshing, error) {
        SettingsSectionLabel("Nível de proteção", "Se o modo mudar, recarregue a página aberta.")
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            adLevels.forEach { (id, label, description) ->
                val active = mode == id
                ListItem(
                    headlineContent = { Text(label) },
                    supportingContent = { Text(description) },
                    leadingContent = {
                        if (legacy) RadioButton(selected = active, onClick = null, enabled = loaded && !saving)
                        else Icon(when (id) {
                            "off" -> Icons.Rounded.GppBad
                            "aggressive" -> Icons.Rounded.GppGood
                            else -> Icons.Rounded.Shield
                        }, contentDescription = null)
                    },
                    trailingContent = if (legacy) null else ({
                        RadioButton(selected = active, onClick = null, enabled = loaded && !saving)
                    }),
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).selectable(
                        selected = active, enabled = loaded && !saving, role = Role.RadioButton,
                    ) {
                        if (!active) scope.launch(start = CoroutineStart.UNDISPATCHED) {
                            saving = true
                            error = null
                            try {
                                withContext(NonCancellable + Dispatchers.IO) {
                                    prefs.setPreference("browser.ad_mode", id)
                                    BrowserAdBlock.mode = id
                                }
                                mode = id
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                error = "Não foi possível salvar o nível de proteção."
                            } finally { saving = false }
                        }
                    },
                )
            }
        }
        SettingsSectionLabel("Listas de filtros", status)
        BrowserFilterAutoUpdateSettings(manualBusy = refreshing)
        val diagnostic = BrowserAdBlock.diagnostic
        if (diagnostic.isNotBlank()) Text(
            "Diagnóstico do motor nativo: $diagnostic",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            enabled = !refreshing,
            onClick = { scope.launch(start = CoroutineStart.UNDISPATCHED) {
                refreshing = true
                error = null
                try { status = BrowserAdBlock.refresh(app) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = "Não foi possível atualizar. As listas salvas continuam ativas." }
                finally { refreshing = false }
            } },
        ) {
            if (!legacy) {
                Icon(Icons.Rounded.Refresh, contentDescription = null)
                Spacer(Modifier.width(8.dp))
            }
            Text(if (refreshing) "Atualizando…" else "Atualizar filtros")
        }
    }
}

@Composable
private fun LinkProfileSettings(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember(app) { DownloadStore(app) }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var cookie by remember { mutableStateOf("") }
    var referer by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    DownloadSettingsLayout(DownloadSettingsPage.LINK_PROFILE, onBack, busy, error) {
        SettingsSectionLabel("Endereço do arquivo")
        Text(
            "As credenciais ficam cifradas e valem somente para este endereço. Salvar também aplica as novas credenciais a downloads pausados ou com falha desse mesmo link.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(url, { url = it }, label = { Text("Link do arquivo") },
            enabled = !busy, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)), singleLine = true)
        OutlinedButton(enabled = !busy && url.isNotBlank(), onClick = {
            val address = url.trim()
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                busy = true
                error = null
                feedback = null
                try {
                    val saved = withContext(Dispatchers.IO) { store.profile(address) }
                    user = saved.optString("user")
                    password = saved.optString("password")
                    cookie = saved.optString("cookie")
                    referer = saved.optString("referer")
                    feedback = "Opções carregadas."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = "Não foi possível carregar as opções do link."
                } finally { busy = false }
            }
        }) { Text("Carregar opções do link") }
        SettingsSectionLabel("Credenciais HTTP")
        OutlinedTextField(user, { user = it }, label = { Text("Usuário HTTP Basic") },
            enabled = !busy, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)), singleLine = true)
        OutlinedTextField(password, { password = it }, label = { Text("Senha") },
            enabled = !busy, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)), singleLine = true)
        SettingsSectionLabel("Cabeçalhos da sessão")
        OutlinedTextField(cookie, { cookie = it }, label = { Text("Cookie da sessão") },
            enabled = !busy, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)), singleLine = true)
        OutlinedTextField(referer, { referer = it }, label = { Text("Referer, se exigido") },
            enabled = !busy, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)), singleLine = true)
        TextButton(enabled = !busy, onClick = { user = ""; password = ""; cookie = ""; referer = "" }) {
            Text("Limpar campos")
        }
        Button(enabled = !busy && url.isNotBlank(), onClick = {
            val address = url.trim()
            val profile = JSONObject().put("user", user).put("password", password)
                .put("cookie", cookie).put("referer", referer)
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                busy = true
                error = null
                feedback = null
                try {
                    val updated = withContext(NonCancellable + Dispatchers.IO) {
                        store.saveProfile(address, profile)
                        val headersToSave = downloadProfileHeaders(profile)
                        var partialFailure = false
                        store.all().filter { it.state in setOf("ERROR", "PAUSED") }.forEach { item ->
                            try {
                                val source = store.secret(item)
                                if (source.getString("url") == address) {
                                    val previous = source.optJSONObject("headers") ?: JSONObject()
                                    val headers = previous.keys().asSequence()
                                        .filter { it.lowercase() !in setOf("authorization", "cookie", "referer") }
                                        .associateWith { previous.getString(it) } + headersToSave
                                    // Applying authentication must not erase a configured checksum.
                                    store.updateSource(
                                        item.id, address, headers, item.json.optString("expectedHash"),
                                        item.json.optString("hashType", "SHA-256"), item.json.optString("destination"),
                                    )
                                }
                            } catch (_: Exception) { partialFailure = true }
                        }
                        runCatching { DownloadScheduling.schedule(app) }.isSuccess && !partialFailure
                    }
                    feedback = if (updated) "Opções salvas." else
                        "Perfil salvo. Alguns downloads podem precisar ser retomados manualmente."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = "Não foi possível salvar. Confira o endereço e as opções do link."
                } finally { busy = false }
            }
        }) { Text("Salvar opções do link") }
        feedback?.let {
            Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

internal fun downloadProfileHeaders(data: JSONObject): Map<String,String> = buildMap {
    data.optString("cookie").takeIf {it.isNotBlank()}?.let { put("Cookie",it) }
    data.optString("referer").takeIf {it.isNotBlank()}?.let { put("Referer",it) }
    data.optString("user").takeIf {it.isNotBlank()}?.let { user ->
        put("Authorization","Basic "+android.util.Base64.encodeToString("$user:${data.optString("password")}".toByteArray(),android.util.Base64.NO_WRAP))
    }
}
