package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import android.content.Context
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import com.reivex.browser.ui.components.VexHistoryEmpty
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.automirrored.rounded.ArrowBack as RoundedArrowBack
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexTransferCard
import com.reivex.browser.ui.components.VexTransferProgress
import com.reivex.browser.ui.components.VexSectionLabel
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

private data class TransferQueueSelection(val action: TransferQueueAction, val ids: List<String>)
private data class TransferHostPauseScope(val group: DownloadQueueGroup, val rows: List<DownloadItem>)
private data class TransferHostPauseCommand(val queueId: String, val targets: List<TransferHostPauseTarget>)
private data class QueueNameEdit(val group: DownloadQueueGroup?)
private data class TransferQueueEntry(val item: DownloadItem, val bucket: TransferBucket)
private data class TransferQueueView(
    val entries: List<TransferQueueEntry>,
    val counts: Map<TransferBucket, Int>,
    val speed: Long,
    val nextActionAt: Long?,
    val sampledAt: Long,
    val availableActions: Map<TransferQueueAction, List<String>>,
)

private val queueActionLock = Mutex()

@Composable
private fun PauseTransferHostDialog(
    reviewed: TransferHostPauseScope,
    store: DownloadStore,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (TransferHostPauseCommand) -> Unit,
) {
    var choices by remember(reviewed) { mutableStateOf<List<TransferHostPauseChoice>?>(null) }
    var selected by remember(reviewed) { mutableStateOf<String?>(null) }
    var query by remember(reviewed) { mutableStateOf("") }
    LaunchedEffect(reviewed, store) {
        choices = withContext(Dispatchers.IO) {
            val scanning = currentCoroutineContext()
            TransferHostPausePolicy.choices(reviewed.rows, reviewed.group.id, store::secret, scanning::ensureActive)
        }
    }
    val selectedChoice = choices?.firstOrNull { it.host == selected }
    val visible = remember(choices, query) {
        choices.orEmpty().filter { it.host.contains(query.trim(), ignoreCase = true) }
    }
    VexAlertDialog(
        shape = MaterialTheme.shapes.extraLarge,
        onDismissRequest = onDismiss,
        title = { Text("Pausar por servidor") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Fila: ${reviewed.group.name}. Apenas os itens elegíveis desta lista serão pausados. Nenhum arquivo será apagado.")
                Text("Usa o domínio do link HTTP(S) original, sem subdomínios ou redirecionamentos. Não inclui sessões do navegador, downloads com cabeçalhos próprios, transmissões identificadas, WebDAV ou espelhos.",
                    style = MaterialTheme.typography.bodySmall)
                when {
                    choices == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    choices.isNullOrEmpty() -> Text("Não há servidores elegíveis nesta lista.")
                    else -> {
                        OutlinedTextField(query, { query = it.take(253) }, label = { Text("Buscar servidor") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        if (visible.isEmpty()) Text("Nenhum servidor corresponde à busca.")
                        LazyColumn(Modifier.heightIn(max = 220.dp).selectableGroup()) {
                            items(visible, key = { it.host }) { choice ->
                                val marked = selected == choice.host
                                Row(
                                    Modifier.fillMaxWidth().selectable(marked, enabled = enabled,
                                        role = Role.RadioButton, onClick = { selected = choice.host }),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = marked, onClick = null, enabled = enabled,
                                        modifier = Modifier.padding(12.dp))
                                    Text("${choice.host} (${choice.targets.size})", maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        selectedChoice?.let { Text("Selecionado: ${it.host}", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && selectedChoice != null, onClick = {
                selectedChoice?.let { onConfirm(TransferHostPauseCommand(reviewed.group.id, it.targets)) }
            }) {
                Text(selectedChoice?.let { "Pausar (${it.targets.size})" } ?: "Pausar")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueueWindowDialog(
    group: DownloadQueueGroup, enabled: Boolean, onDismiss: () -> Unit,
    onSave: (DownloadQueueWindow?) -> Unit,
) {
    val context = LocalContext.current
    var days by remember(group.id) { mutableIntStateOf(group.window?.weekdays ?: 127) }
    var start by remember(group.id) { mutableIntStateOf(group.window?.start ?: 8 * 60) }
    var end by remember(group.id) { mutableIntStateOf(group.window?.end ?: 22 * 60) }
    var once by remember(group.id) { mutableStateOf(group.window?.isOneShot ?: false) }
    var strictEnd by remember(group.id) { mutableStateOf(group.window?.strictEnd ?: false) }
    var silent by remember(group.id) { mutableStateOf(group.window?.silent ?: false) }
    var autoOff by remember(group.id) { mutableStateOf(group.window?.disableOnComplete ?: false) }
    fun pickTime(value: Int, change: (Int) -> Unit) {
        android.app.TimePickerDialog(context, { _, h, m -> change(h * 60 + m) },
            value / 60, value % 60, DateFormat.is24HourFormat(context)).show()
    }
    VexAlertDialog(
        shape = MaterialTheme.shapes.extraLarge,
        onDismissRequest = onDismiss, title = { Text("Agendamento da fila") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("A fila ${group.name} inicia apenas nos horários selecionados. O Android pode adiar o início; fora da janela não há novas transferências.")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected = !once, enabled = enabled, onClick = { once = false }, label = { Text("Repetir por dias") })
                    FilterChip(selected = once, enabled = enabled, onClick = { once = true }, label = { Text("Executar uma vez") })
                }
                if (once) Text("Usa o próximo início marcado. Se já houver uma janela aberta, usa a próxima.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("Seg", "Ter", "Qua", "Qui", "Sex", "Sáb", "Dom").forEachIndexed { i, label ->
                        val bit = 1 shl i
                        FilterChip(selected = days and bit != 0, onClick = { days = days xor bit },
                            label = { Text(label) }, enabled = enabled)
                    }
                }
                TextButton(enabled = enabled, onClick = { pickTime(start) { start = it } }) {
                    Text("Início: ${formatQueueLocalMinute(start)}")
                }
                TextButton(enabled = enabled, onClick = { pickTime(end) { end = it } }) {
                    Text("Fim: ${formatQueueLocalMinute(end)}" + if (start > end) " (dia seguinte)" else "")
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(selected = strictEnd, enabled = enabled, onClick = { strictEnd = !strictEnd },
                        label = { Text("Pausar transferências ao fim") })
                    FilterChip(selected = autoOff, enabled = enabled, onClick = { autoOff = !autoOff },
                        label = { Text("Desativar quando a fila terminar") })
                    FilterChip(selected = silent, enabled = enabled, onClick = { silent = !silent },
                        label = { Text("Silenciar avisos da fila") })
                }
                if (strictEnd) Text("Mantém os dados já baixados. Arquivos em verificação ou gravação final podem terminar.", style = MaterialTheme.typography.bodySmall)
                if (autoOff) Text("Após uma conclusão bem-sucedida, desativa e retém a fila quando não houver mais itens a concluir.", style = MaterialTheme.typography.bodySmall)
                if (silent) Text("O Android ainda exige a notificação do serviço ativo.", style = MaterialTheme.typography.bodySmall)
                if (group.window != null) TextButton(enabled = enabled, onClick = { onSave(null) }) {
                    Text("Remover janela")
                }
                if (days == 0 || start == end) Text("Selecione pelo menos um dia e horários diferentes.",
                    color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && days != 0 && start != end,
                onClick = {
                    val now = System.currentTimeMillis()
                    val schedule = DownloadQueueWindow(days, start, end, strictEnd = strictEnd,
                        silent = silent, disableOnComplete = autoOff, configuredAt = now)
                    val old = group.window
                    val sameOneShot = old?.isOneShot == true && old.weekdays == days &&
                        old.start == start && old.end == end && old.oneShotEnd > now
                    onSave(when {
                        !once -> schedule
                        sameOneShot -> checkNotNull(old).let {
                            schedule.copy(oneShotStart = it.oneShotStart, oneShotEnd = it.oneShotEnd)
                        }
                        else -> schedule.oneShot(now)
                    })
                }) { Text("Salvar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun UnavailableLinkReviewDialog(
    rows: List<Pair<UnavailableLinkReviewSummary, String>>,
    onDismiss: () -> Unit,
) {
    VexAlertDialog(
        shape = MaterialTheme.shapes.extraLarge,
        onDismissRequest = onDismiss,
        title = { Text("Links indisponíveis") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rows.isEmpty()) {
                    Text("Nenhuma falha de acesso confirmada nos downloads desta visualização.")
                } else {
                    Text("Motivos registrados pelo servidor. Abrir esta lista não verifica os links novamente.")
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(rows, key = { it.first.id }) { (entry, name) ->
                            Column {
                                Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.titleSmall)
                                Text("HTTP ${entry.reason.httpStatus} · ${entry.reason.label}",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    Text("Para substituir um endereço, abra o download e use Atualizar link.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

private fun DownloadItem.retryGuardUntil(): Long =
    maxOf(
        transferRetryGuardUntil(state, json.optLong("nextAttempt"), json.optInt("lastHttpStatus")),
        protectedDownloadRetryUntil(state, json.optLong("nextAttempt"), json.optInt("lastHttpStatus"),
            json.optLong(DOWNLOAD_SERVER_RETRY_UNTIL)),
    )

private fun DownloadItem.needsFreshLink(): Boolean =
    downloadCardAction(state, json.optInt("lastHttpStatus", -1)) == DownloadCardAction.RENEW_LINK

private fun queueView(items: List<DownloadItem>, now: Long): TransferQueueView {
    val counts = mutableMapOf<TransferBucket, Int>()
    val actions = TransferQueueAction.entries.associateWith { mutableListOf<String>() }
    var speed = 0L
    var nextActionAt: Long? = null
    val rows = buildList {
        items.forEach { item ->
            val state = item.state
            val bucket = TransferBucket.from(state, item.json.optLong("nextAttempt")) ?: return@forEach
            add(TransferQueueEntry(item, bucket))
            counts[bucket] = counts.getOrDefault(bucket, 0) + 1
            speed = addTransferSpeed(speed, state, item.json.optLong("speed"))
            val guard = item.retryGuardUntil()
            if (guard > now) nextActionAt = minOf(nextActionAt ?: guard, guard)
            TransferQueueAction.entries.forEach { action ->
                if (action.accepts(state) && (action == TransferQueueAction.PAUSE || guard <= now) &&
                    !(action == TransferQueueAction.RETRY && item.needsFreshLink())) {
                    actions.getValue(action).add(item.id)
                }
            }
        }
    }
    return TransferQueueView(rows, counts, speed, nextActionAt, now, actions)
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun TransferCenterScreen(
    onBack: () -> Unit,
    scheduledOnly: Boolean = false,
    workspaceSelector: (@Composable (enabled: Boolean) -> Unit)? = null,
    isActive: Boolean = true,
    onAddDownload: (() -> Unit)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext
    val store = remember(app) { DownloadStore(app) }
    val scope = rememberCoroutineScope()
    val snapshot by DownloadSnapshots.items.collectAsStateWithLifecycle()
    val downloadPresentation = remember(context) { DownloadPresentationPreferences(context) }
    val speedDisplay = downloadPresentation.speedDisplay
    val speedInBits = downloadPresentation.speedInBits
    var retryClock by remember { mutableLongStateOf(0L) }
    var queueGroups by remember { mutableStateOf<List<DownloadQueueGroup>>(emptyList()) }
    var selectedQueueId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedQueue = queueGroups.firstOrNull { it.id == selectedQueueId }
    val groupsById = remember(queueGroups) { queueGroups.associateBy { it.id } }
    val view = remember(snapshot, retryClock, selectedQueue?.id, scheduledOnly) {
        val groupId = selectedQueue?.id.takeUnless { scheduledOnly }
        val scoped = if (groupId == null) snapshot else snapshot.asSequence()
            .filter { it.queueGroupId == groupId }
            .sortedWith(compareByDescending<DownloadItem> { it.json.optBoolean(DOWNLOAD_PREFER_NEXT) }
                .thenByDescending { DownloadQueuePriority.fromRank(it.json.optInt("priority")).rank }
                .then(downloadQueuePlacementOrder)).toList()
        queueView(scoped, System.currentTimeMillis())
    }
    val scheduledRows = remember(view, scheduledOnly) {
        if (!scheduledOnly) emptyList() else view.entries.mapNotNull { entry ->
            scheduledTransferStart(entry.item.state, entry.item.json.optLong("earliestStart"), view.sampledAt)
                ?.let { at -> at to entry }
        }.sortedBy { it.first }
    }
    val nextChange = listOfNotNull(view.nextActionAt, scheduledRows.firstOrNull()?.first).minOrNull()
    LaunchedEffect(nextChange, retryClock, isActive) {
        if (!isActive) return@LaunchedEffect
        nextChange?.let { at ->
            // Only the nearest control becoming available needs a UI wake. No storage read.
            delay((at - System.currentTimeMillis()).coerceAtLeast(1L))
            retryClock = System.currentTimeMillis()
        }
    }
    var filter by rememberSaveable(stateSaver = com.reivex.browser.ui.components.nullableEnumNameSaver<TransferBucket>()) { mutableStateOf<TransferBucket?>(null) }
    var loadVersion by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var schedulingFailed by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<TransferQueueSelection?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var showQueues by remember { mutableStateOf(false) }
    var showStatusMenu by remember { mutableStateOf(false) }
    var editQueueName by remember { mutableStateOf<QueueNameEdit?>(null) }
    var editQueueScheduling by remember { mutableStateOf<DownloadQueueGroup?>(null) }
    var editQueueWindow by remember { mutableStateOf<DownloadQueueGroup?>(null) }
    var queueToDelete by remember { mutableStateOf<DownloadQueueGroup?>(null) }
    var downloadToMove by remember { mutableStateOf<DownloadItem?>(null) }
    var batchMoveOpen by remember { mutableStateOf(false) }
    var pauseHostScope by remember { mutableStateOf<TransferHostPauseScope?>(null) }
    var unavailableReviewOpen by remember(isActive, selectedQueueId, filter) { mutableStateOf(false) }
    LaunchedEffect(isActive, selectedQueue?.id) {
        if (!isActive || pauseHostScope?.group?.id != selectedQueue?.id) pauseHostScope = null
    }

    // The transfer job and its worker already publish progress to DownloadSnapshots.
    // Read storage on entry or explicit refresh, not on another polling loop.
    LaunchedEffect(store, loadVersion, isActive) {
        if (!isActive) return@LaunchedEffect
        loading = true
        loadFailed = false
        try {
            queueGroups = withContext(Dispatchers.IO) {
                val groups = store.downloadQueues()
                DownloadSnapshots.items.value = store.all()
                groups
            }
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadFailed = true
        } finally {
            loading = false
        }
    }

    fun execute(selection: TransferQueueSelection?, hostPause: TransferHostPauseCommand? = null) {
        if (busy || loading) return
        if (hostPause != null && (!isActive || loadFailed || selectedQueue?.id != hostPause.queueId)) return
        if (!queueActionLock.tryLock()) {
            notice = "Já há outra ação em andamento. Aguarde e tente novamente."
            return
        }
        busy = true
        notice = null
        // Do not leave persisted resume changes without the requested wake if this screen
        // is removed during the explicit operation (e.g. rotation or switching destinations).
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            if (hostPause != null) {
                                val outcome = performTransferHostPause(hostPause.queueId, hostPause.targets, store::pauseReviewedHostTransfer)
                                TransferQueueResult(outcome.changed, outcome.skipped, outcome.failed, false, false)
                            } else if (selection == null) {
                                DownloadScheduling.schedule(app)
                                null
                            } else applyTransferQueueAction(selection.ids, selection.action,
                                state = { id ->
                                    store.get(id)?.takeIf {
                                        (selection.action == TransferQueueAction.PAUSE ||
                                            it.retryGuardUntil() <= System.currentTimeMillis()) &&
                                            !(selection.action == TransferQueueAction.RETRY && it.needsFreshLink())
                                    }?.state
                                }, control = store::control,
                                schedule = { DownloadScheduling.schedule(app) })
                        }
                        if (result == null || result.schedulingAttempted) {
                            schedulingFailed = result?.schedulingFailed == true
                        }
                        notice = if (result == null) "Ativação da fila solicitada ao Android."
                        else buildString {
                            append("${result.changed} ${if (hostPause == null) "atualizados" else "pausados"}")
                            if (result.skipped > 0) append(" · ${result.skipped} sem mudança confirmada")
                            if (result.failed > 0) append(" · ${result.failed} com falha ao verificar ou ajustar")
                            append(".")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (selection == null && hostPause == null) schedulingFailed = true
                        notice = "Não foi possível concluir a solicitação."
                    } finally {
                        try {
                            withContext(Dispatchers.IO) { DownloadSnapshots.items.value = store.all() }
                            loaded = true
                            loadFailed = false
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            loadFailed = true
                        }
                    }
                }
            } finally {
                queueActionLock.unlock()
                busy = false
            }
        }
    }

    fun <T> executeQueue(requestWake: Boolean = false, onSuccess: ((T) -> Unit)? = null, operation: () -> T) {
        if (busy || loading || loadFailed) return
        if (!queueActionLock.tryLock()) {
            notice = "Já há outra ação em andamento. Aguarde e tente novamente."
            return
        }
        busy = true
        notice = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) {
                    try {
                        val result = withContext(Dispatchers.IO) { operation() }
                        onSuccess?.invoke(result)
                        if (requestWake) {
                            schedulingFailed = withContext(Dispatchers.IO) {
                                runCatching { DownloadScheduling.schedule(app) }.isFailure
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: IllegalArgumentException) {
                        notice = e.message ?: "Não foi possível alterar a fila."
                    } catch (_: Exception) {
                        notice = "Não foi possível concluir a alteração da fila."
                    } finally {
                        try {
                            queueGroups = withContext(Dispatchers.IO) {
                                val groups = store.downloadQueues()
                                DownloadSnapshots.items.value = store.all()
                                groups
                            }
                            loaded = true
                            loadFailed = false
                            if (queueGroups.none { it.id == selectedQueueId }) selectedQueueId = null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            loadFailed = true
                        }
                    }
                }
            } finally {
                queueActionLock.unlock()
                busy = false
            }
        }
    }

    val queueControlsEnabled = loaded && !loadFailed && !loading && !busy
    if (unavailableReviewOpen && isActive && !scheduledOnly) {
        val rows = remember(view.entries, filter) {
            val observed = view.entries.filter { it.item.state == "ERROR" && (filter == null || it.bucket == filter) }
                .map { it.item }
            val summaries = observed.groupBy { it.queueGroupId }.flatMap { (groupId, items) ->
                UnavailableLinkReviewPolicy.summaries(
                    items.map { item ->
                        UnavailableLinkReviewFacts(
                            id = item.id, state = item.state, createdAtMillis = item.json.optLong("created"),
                            lastHttpStatus = item.json.optInt("lastHttpStatus", -1),
                            lastFailurePhase = item.json.optString("lastFailurePhase"),
                            attempts = item.json.optInt("attempts"),
                            verifiedWorkspaceId = null, // The already visible local queue, not a browser session.
                            queueGroupId = groupId, visible = true,
                            webDav = item.json.optBoolean(DOWNLOAD_WEBDAV_SOURCE),
                            cleanupPending = item.json.optBoolean("transferCleanupPending"),
                        )
                    },
                    UnavailableLinkReviewScope.AllVisibleQueue(groupId, filter),
                )
            }.associateBy(UnavailableLinkReviewSummary::id)
            observed.asSequence().mapNotNull { item ->
                summaries[item.id]?.let { review ->
                    val name = item.name.trim().takeUnless { it.isBlank() || "://" in it } ?: "Download sem nome"
                    Triple(review, name, item.json.optLong("created"))
                }
            }.distinctBy { it.first.id }
                .sortedWith(compareByDescending<Triple<UnavailableLinkReviewSummary, String, Long>> { it.third }
                    .thenBy { it.first.id })
                .map { it.first to it.second }.toList()
        }
        UnavailableLinkReviewDialog(rows) { unavailableReviewOpen = false }
    }
    BackHandler(enabled = isActive && busy) { /* Finishes the confirmed operation before leaving by Back. */ }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val useExpandedHeader = maxHeight >= 480.dp
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
        ) {
            if (workspaceSelector != null) {
                val title: @Composable () -> Unit = {
                    Text("Downloads", modifier = Modifier.semantics { heading() })
                }
                val back: @Composable () -> Unit = {
                    IconButton(onClick = onBack, enabled = !busy) {
                        Icon(Icons.AutoMirrored.Rounded.RoundedArrowBack, "Voltar")
                    }
                }
                val actions: @Composable RowScope.() -> Unit = {
                    if (!scheduledOnly && onAddDownload != null) {
                        IconButton(onClick = onAddDownload, enabled = !busy) {
                            Icon(Icons.Default.Add, "Novo download")
                        }
                    }
                    IconButton(onClick = { loadVersion++ }, enabled = !busy && !loading) {
                        Icon(Icons.Default.Refresh, "Atualizar fila")
                    }
                    if (!scheduledOnly) Box {
                        IconButton(
                            onClick = { showMenu = true },
                            enabled = loaded && !loadFailed && !loading && !busy,
                        ) {
                            Icon(Icons.Default.MoreVert, "Ações e gerenciamento da fila")
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            TransferQueueAction.entries.forEach { action ->
                                val targets = view.availableActions.getValue(action)
                                DropdownMenuItem(
                                    text = { Text("${action.bulkLabel} (${targets.size})") },
                                    leadingIcon = {
                                        Icon(when (action) {
                                            TransferQueueAction.PAUSE -> Icons.Rounded.Pause
                                            TransferQueueAction.RESUME -> Icons.Rounded.PlayArrow
                                            TransferQueueAction.RETRY -> Icons.Rounded.Refresh
                                        }, contentDescription = null)
                                    },
                                    enabled = targets.isNotEmpty(),
                                    onClick = {
                                        showMenu = false
                                        pending = TransferQueueSelection(action, targets)
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Revisar links indisponíveis") },
                                leadingIcon = { Icon(Icons.Rounded.LinkOff, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    if (isActive && queueControlsEnabled) unavailableReviewOpen = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Pausar por servidor") },
                                leadingIcon = { Icon(Icons.Rounded.Dns, contentDescription = null) },
                                onClick = {
                                    showMenu = false
                                    val group = selectedQueue
                                    if (group == null) {
                                        notice = "Escolha uma fila específica antes de pausar por servidor."
                                    } else {
                                        pauseHostScope = TransferHostPauseScope(
                                            group,
                                            view.entries.filter { filter == null || it.bucket == filter }.map { it.item },
                                        )
                                    }
                                },
                            )
                            HorizontalDivider()
                            Text(
                                "Gerenciar filas",
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            DropdownMenuItem(
                                text = { Text("Criar fila") },
                                leadingIcon = { Icon(Icons.Rounded.FormatListNumbered, contentDescription = null) },
                                enabled = queueControlsEnabled,
                                onClick = {
                                    showMenu = false
                                    editQueueName = QueueNameEdit(null)
                                },
                            )
                            if (view.entries.any {
                                (filter == null || it.bucket == filter) && canMoveDownloadInBatch(it.item.state)
                            }) {
                                DropdownMenuItem(
                                    text = { Text("Editar downloads em lote") },
                                    enabled = queueControlsEnabled,
                                    onClick = {
                                        showMenu = false
                                        batchMoveOpen = true
                                    },
                                )
                            }
                            selectedQueue?.let { group ->
                                DropdownMenuItem(
                                    text = { Text("Limite e prioridade da fila") },
                                    enabled = queueControlsEnabled,
                                    onClick = {
                                        showMenu = false
                                        editQueueScheduling = group
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(group.window?.summary() ?: "Agendamento da fila") },
                                    enabled = queueControlsEnabled,
                                    onClick = {
                                        showMenu = false
                                        editQueueWindow = group
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(if (group.held) "Liberar novos inícios" else "Suspender novos inícios") },
                                    enabled = queueControlsEnabled,
                                    onClick = {
                                        showMenu = false
                                        executeQueue(requestWake = group.held) {
                                            store.setDownloadQueueHeld(group.id, !group.held)
                                        }
                                    },
                                )
                                if (group.id != DEFAULT_DOWNLOAD_QUEUE_GROUP_ID) {
                                    DropdownMenuItem(
                                        text = { Text("Renomear fila") },
                                        enabled = queueControlsEnabled,
                                        onClick = {
                                            showMenu = false
                                            editQueueName = QueueNameEdit(group)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Excluir fila") },
                                        enabled = queueControlsEnabled,
                                        onClick = {
                                            showMenu = false
                                            queueToDelete = group
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                if (useExpandedHeader) {
                    LargeTopAppBar(
                        title = title,
                        navigationIcon = back,
                        actions = actions,
                        windowInsets = WindowInsets(0, 0, 0, 0),
                        scrollBehavior = scrollBehavior,
                    )
                } else {
                    TopAppBar(
                        title = title,
                        navigationIcon = back,
                        actions = actions,
                        windowInsets = WindowInsets(0, 0, 0, 0),
                    )
                }
            } else {
                VexScreenHeader(
                    if (scheduledOnly) "Downloads agendados" else "Central da fila",
                    onBack = if (busy) null else onBack,
                ) {
                    IconButton(onClick = { loadVersion++ }, enabled = !busy && !loading) {
                        Icon(Icons.Default.Refresh, "Atualizar fila")
                    }
                }
            }
            workspaceSelector?.invoke(!busy)

            if (!scheduledOnly && loaded) {
                DownloadsSummaryStrip(
                    DownloadSummary(
                        active = view.counts.getOrDefault(TransferBucket.RUNNING, 0),
                        queued = view.counts.getOrDefault(TransferBucket.WAITING, 0) +
                            view.counts.getOrDefault(TransferBucket.RETRYING, 0),
                        completed = 0,
                        bytesPerSecond = view.speed,
                    ),
                    speedInBits = speedInBits,
                )
                val statusLabel = filter?.let {
                    "${it.label} (${view.counts.getOrDefault(it, 0)})"
                } ?: "Todos (${view.entries.size})"
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FlowRow(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box {
                            FilledTonalButton(
                                onClick = { showQueues = true },
                                enabled = queueControlsEnabled,
                                shape = MaterialTheme.shapes.small,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(selectedQueue?.name ?: "Todas as filas", maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = null,
                                    modifier = Modifier.size(18.dp))
                            }
                            DropdownMenu(expanded = showQueues, onDismissRequest = { showQueues = false }) {
                                DropdownMenuItem(
                                    text = { Text("Todas as filas") },
                                    leadingIcon = { Icon(Icons.Rounded.FormatListNumbered, contentDescription = null) },
                                    onClick = {
                                        selectedQueueId = null
                                        filter = null
                                        showQueues = false
                                    },
                                )
                                queueGroups.forEach { group ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (group.held) "${group.name} · inícios suspensos" else group.name,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        onClick = {
                                            selectedQueueId = group.id
                                            filter = null
                                            showQueues = false
                                        },
                                    )
                                }
                            }
                        }
                        Box {
                            FilledTonalButton(
                                onClick = { showStatusMenu = true },
                                enabled = queueControlsEnabled,
                                shape = MaterialTheme.shapes.small,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Text(statusLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = null,
                                    modifier = Modifier.size(18.dp))
                            }
                            DropdownMenu(expanded = showStatusMenu, onDismissRequest = { showStatusMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("Todos (${view.entries.size})") },
                                    onClick = {
                                        filter = null
                                        showStatusMenu = false
                                    },
                                )
                                TransferBucket.entries.forEach { bucket ->
                                    DropdownMenuItem(
                                        text = {
                                            Text("${bucket.label} (${view.counts.getOrDefault(bucket, 0)})")
                                        },
                                        onClick = {
                                            filter = bucket
                                            showStatusMenu = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(
                    Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
            }

            if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 112.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
            if (loadFailed) item("load-error") {
                VexEmptyState("Não foi possível atualizar a fila",
                    if (loaded) "Os dados exibidos são da última leitura bem-sucedida." else "Tente consultar o armazenamento local novamente.",
                    action = { TextButton(onClick = { loadVersion++ }, enabled = !busy && !loading) { Text("Tentar novamente") } })
            }
            if (notice != null || schedulingFailed) item("notice") {
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(notice.orEmpty(), style = MaterialTheme.typography.bodyLarge)
                    if (schedulingFailed) {
                        Text("A fila pode ter sido alterada, mas não foi possível solicitar a retomada ao Android.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { execute(null) }, enabled = loaded && !busy && !loading) {
                            Text("Solicitar retomada da fila")
                        }
                    }
                }
            }
            if (loaded) {
                if (scheduledOnly) {
                    item("summary") {
                        VexSectionLabel(
                            "Próximos horários",
                            "A lista mostra os horários definidos por você. Pausas e regras de rede continuam valendo.",
                        )
                        val delay = remember { DownloadAdvancedPreferences(context).scheduleMinutes }
                        if (delay > 0) Text("Novos links aguardam $delay min após serem adicionados.", style = MaterialTheme.typography.bodySmall)
                        queueGroups.filter { it.window != null }.forEach { group ->
                            Text("${group.name}: ${group.window?.summary()}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                val rows = if (scheduledOnly) scheduledRows.map { it.second }
                    else view.entries.filter { filter == null || it.bucket == filter }
                if (rows.isEmpty()) item("empty") {
                    if (scheduledOnly) {
                        VexEmptyState(
                            "Nenhum download agendado",
                            "Para definir ou alterar um horário, abra o menu do item em Downloads e escolha Agendar início.",
                        )
                    } else {
                        VexHistoryEmpty(
                            text = if (filter == null) {
                                "Nenhum download na fila. Downloads concluídos e cancelados ficam no histórico."
                            } else {
                                "Nada encontrado. Ajuste os filtros ou a fila selecionada."
                            },
                            icon = Icons.Outlined.FileDownload,
                            modifier = Modifier.fillParentMaxHeight().fillMaxWidth(),
                        )
                    }
                }
                items(rows, key = { "transfer:${it.item.id}" }) { entry ->
                    val member = groupsById[entry.item.queueGroupId]
                    TransferQueueCard(context, entry, view.sampledAt, queueControlsEnabled,
                        speedDisplay = speedDisplay, speedInBits = speedInBits,
                        queueLabel = member?.let {
                            if (it.held) "${it.name} · inícios suspensos" else it.name
                        }.takeUnless { scheduledOnly },
                        onReorder = if (!scheduledOnly && selectedQueue != null &&
                            canMoveDownloadInBatch(entry.item.state)) {
                            { move ->
                                val target = DownloadBatchEditTarget.of(entry.item)
                                executeQueue(onSuccess = { changed: Boolean ->
                                    notice = if (changed) "Ordem atualizada para este nível de prioridade."
                                    else "O item já está nessa posição ou não há outros da mesma prioridade."
                                }) { store.reorderQueuedDownload(target, move) }
                            }
                        } else null,
                        onMoveQueue = if (!scheduledOnly && queueGroups.size > 1 &&
                            entry.item.state !in setOf("DOWNLOADING", "VERIFYING", "SAVING")) {
                            { downloadToMove = entry.item }
                        } else null) { action ->
                        execute(TransferQueueSelection(action, listOf(entry.item.id)))
                    }
                }
            }
        }
    }
        }
    }
    editQueueName?.let { edit ->
        var name by remember(edit) { mutableStateOf(edit.group?.name.orEmpty()) }
        VexAlertDialog(
            shape = MaterialTheme.shapes.extraLarge,
            onDismissRequest = { editQueueName = null },
            title = { Text(if (edit.group == null) "Criar fila" else "Renomear fila") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it.take(40) },
                    singleLine = true, label = { Text("Nome da fila") })
            },
            confirmButton = {
                TextButton(enabled = queueControlsEnabled && name.isNotBlank(), onClick = {
                    editQueueName = null
                    val clean = name.trim()
                    executeQueue {
                        if (edit.group == null) store.createDownloadQueue(clean)
                        else store.renameDownloadQueue(edit.group.id, clean)
                    }
                }) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = { editQueueName = null }) { Text("Cancelar") } },
        )
    }
    editQueueScheduling?.let { group ->
        var limit by remember(group.id) { mutableIntStateOf(group.parallelLimit) }
        var high by remember(group.id) { mutableStateOf(group.highPriority) }
        var rate by remember(group.id) { mutableIntStateOf(group.rateKiB) }
        VexAlertDialog(onDismissRequest = { editQueueScheduling = null }, title = { Text(group.name) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Downloads simultâneos nesta fila")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        (0..MAX_QUEUE_SIMULTANEOUS).forEach { count ->
                            FilterChip(selected = limit == count, onClick = { limit = count },
                                label = { Text(if (count == 0) "Usar global" else count.toString()) })
                        }
                    }
                    FilterChip(selected = high, onClick = { high = !high },
                        label = { Text("Prioridade alta") })
                    Text("Velocidade total da fila")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        downloadableItemRates.forEach { value ->
                            FilterChip(selected = rate == value, onClick = { rate = value },
                                label = { Text(if (value == 0) "Sem limite adicional" else "$value KiB/s") })
                        }
                    }
                    Text("Simultaneidade e prioridade só afetam os próximos inícios. A velocidade é compartilhada entre as transferências desta fila e não substitui outros limites.",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = queueControlsEnabled, onClick = {
                    editQueueScheduling = null
                    executeQueue(requestWake = !group.held) { store.setDownloadQueueScheduling(group.id, limit, high, rate) }
                }) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = { editQueueScheduling = null }) { Text("Cancelar") } })
    }
    editQueueWindow?.let { group ->
        QueueWindowDialog(group, queueControlsEnabled,
            onDismiss = { editQueueWindow = null },
            onSave = { window ->
                editQueueWindow = null
                executeQueue(requestWake = !group.held) { store.setDownloadQueueWindow(group.id, window) }
            })
    }
    queueToDelete?.let { group ->
        VexAlertDialog(
            shape = MaterialTheme.shapes.extraLarge,
            onDismissRequest = { queueToDelete = null },
            title = { Text("Excluir ${group.name}?") },
            text = { Text("Os downloads, arquivos e pausas individuais serão preservados. " +
                "Os itens passam à fila Padrão e poderão começar conforme as regras dela.") },
            confirmButton = {
                TextButton(enabled = queueControlsEnabled, onClick = {
                    queueToDelete = null
                    executeQueue(requestWake = true) { store.deleteDownloadQueue(group.id) }
                }) { Text("Excluir fila") }
            },
            dismissButton = { TextButton(onClick = { queueToDelete = null }) { Text("Cancelar") } },
        )
    }
    downloadToMove?.let { download ->
        VexAlertDialog(
            shape = MaterialTheme.shapes.extraLarge,
            onDismissRequest = { downloadToMove = null },
            title = { Text("Mover para outra fila") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    queueGroups.filterNot { it.id == download.queueGroupId }.forEach { group ->
                        TextButton(enabled = queueControlsEnabled, onClick = {
                            downloadToMove = null
                            executeQueue(requestWake = !group.held) { store.assignDownloadQueue(download.id, group.id) }
                        }) { Text(if (group.held) "${group.name} · inícios suspensos" else group.name) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { downloadToMove = null }) { Text("Cancelar") } },
        )
    }
    if (batchMoveOpen && isActive) {
        val eligible = remember(view.entries, filter) {
            view.entries.filter { (filter == null || it.bucket == filter) && canMoveDownloadInBatch(it.item.state) }
                .map { it.item }
        }
        DownloadBatchQueueEditDialog(eligible, queueGroups, queueControlsEnabled,
            onDismiss = { batchMoveOpen = false },
            onSave = { selection, edit ->
                batchMoveOpen = false
                executeQueue(
                    requestWake = edit.earliestStart != null || edit.queueId != null || edit.priority != null,
                    onSuccess = { outcome: DownloadBatchEditResult ->
                        notice = "${outcome.changed} atualizados · ${outcome.unchanged} sem mudança · " +
                            "${outcome.rejected} não elegíveis. Arquivos e partes existentes foram preservados."
                    },
                ) { store.editQueuedDownloads(selection, edit) }
            })
    }
    pauseHostScope?.takeIf { isActive && selectedQueue?.id == it.group.id }?.let { reviewed ->
        PauseTransferHostDialog(reviewed, store, queueControlsEnabled,
            onDismiss = { pauseHostScope = null },
            onConfirm = { command ->
                pauseHostScope = null
                execute(null, hostPause = command)
            })
    }
    pending?.let { confirmation ->
        val explanation = when (confirmation.action) {
            TransferQueueAction.PAUSE -> "Interrompe os itens ainda elegíveis. Nenhum arquivo será apagado."
            TransferQueueAction.RESUME -> "Recoloca os pausados elegíveis na fila, mantendo agendamentos, esperas pendentes e regras de rede."
            TransferQueueAction.RETRY -> "Recoloca falhas na fila. Itens aguardando tentativa automática seguem o horário previsto. Falhas de integridade não serão reiniciadas."
        }
        VexAlertDialog(onDismissRequest = { pending = null }, title = { Text(confirmation.action.bulkLabel) },
            text = {
                val scopeLabel = selectedQueue?.let { "na fila ${it.name}" } ?: "em todas as filas"
                Text("${confirmation.ids.size} itens $scopeLabel, não apenas no filtro de estado atual. $explanation")
            },
            confirmButton = { TextButton(onClick = { pending = null; execute(confirmation) },
                enabled = !loadFailed && !loading && !busy) { Text("Confirmar") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancelar") } })
    }
}

@Composable
private fun TransferQueueCard(
    context: Context,
    entry: TransferQueueEntry,
    now: Long,
    controlsEnabled: Boolean,
    queueLabel: String?,
    onMoveQueue: (() -> Unit)?,
    onReorder: ((DownloadQueueMove) -> Unit)?,
    speedDisplay: DownloadSpeedDisplay,
    speedInBits: Boolean,
    action: (TransferQueueAction) -> Unit,
) {
    val item = entry.item
    val label = DownloadState.labels[item.state] ?: entry.bucket.label
    val stateDetail = item.json.optString("message").takeIf {
        entry.bucket in setOf(TransferBucket.WAITING, TransferBucket.RETRYING, TransferBucket.ATTENTION) &&
            it.isNotBlank() && it != label
    }
    val nextAttempt = item.json.optLong("nextAttempt")
    val earliest = item.json.optLong("earliestStart")
    val speed = item.downloadRate(speedDisplay)
    val total = downloadDisplaySize(item)
    val size = Formatter.formatShortFileSize(context, item.bytes.coerceAtLeast(0))
    val totalLabel = total?.let {
        val displayed = if (it.exact) it.bytes else DownloadSizeIntelligence.roundedForDisplay(it.bytes)
        (if (it.exact) "" else "≈ ") + Formatter.formatShortFileSize(context, displayed)
    }
    val actionForState = TransferQueueAction.entries.firstOrNull {
        it.accepts(item.state) && !(it == TransferQueueAction.RETRY && item.needsFreshLink())
    }
    val blockedRetry = item.retryGuardUntil() > now
    val nextAllowed = when (entry.bucket) {
        TransferBucket.RETRYING, TransferBucket.PAUSED -> maxOf(nextAttempt, earliest)
        TransferBucket.WAITING -> earliest
        TransferBucket.ATTENTION -> item.retryGuardUntil()
        TransferBucket.RUNNING -> 0L
    }.takeIf { it > now }
    VexTransferCard {
        Text(item.name.ifBlank { "Download sem nome" }, style = MaterialTheme.typography.titleSmall,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (queueLabel != null) {
            Text("Fila: $queueLabel", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(label, style = MaterialTheme.typography.labelLarge,
            color = if (entry.bucket == TransferBucket.ATTENTION) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(buildString {
            append(if (totalLabel != null) "$size de $totalLabel" else "$size recebidos")
            if (speed != null) {
                val formatted = if (speedInBits) formatBitsPerSecond(speed) else "${Formatter.formatShortFileSize(context, speed)}/s"
                append(if (speedDisplay == DownloadSpeedDisplay.AVERAGE) " · Média: $formatted" else " · $formatted")
            }
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (entry.bucket == TransferBucket.RUNNING) {
            val percent = downloadPercent(item)
            VexTransferProgress(percent?.let { it / 100f })
        }
        if (nextAllowed != null) {
            val date = remember(context, nextAllowed) {
                val at = Date(nextAllowed)
                "${DateFormat.getMediumDateFormat(context).format(at)} às ${DateFormat.getTimeFormat(context).format(at)}"
            }
            Text("Não antes de $date", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (stateDetail != null) Text(stateDetail, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (actionForState != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = controlsEnabled &&
                (actionForState == TransferQueueAction.PAUSE || !blockedRetry), onClick = { action(actionForState) }) {
                Text(actionForState.label)
            }
        }
        if (onMoveQueue != null) {
            TextButton(enabled = controlsEnabled, onClick = onMoveQueue) { Text("Mover para outra fila") }
        }
        if (onReorder != null) {
            var open by remember(item.id) { mutableStateOf(false) }
            Box {
                TextButton(enabled = controlsEnabled, onClick = { open = true }) { Text("Ordem na fila") }
                DropdownMenu(open, { open = false }) {
                    DownloadQueueMove.entries.forEach { move ->
                        DropdownMenuItem(text = { Text(move.label) }, onClick = { open = false; onReorder(move) })
                    }
                }
            }
        }
    }
}
