package com.reivex.browser.downloads

import android.content.Context
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.rememberUpdatedState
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

private data class TransferQueueSelection(
    val action: TransferQueueAction,
    val ids: List<String>,
    val reviewedRetries: List<ReviewedTransferRetry>? = null,
    val reviewedQueue: DownloadQueueGroup? = null,
)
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
private fun BatchQueueMoveDialog(
    items: List<DownloadItem>,
    groups: List<DownloadQueueGroup>,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onMove: (Set<String>, DownloadQueueGroup) -> Unit,
) {
    var chosen by remember { mutableStateOf(emptySet<String>()) }
    var targetId by remember { mutableStateOf<String?>(null) }
    var targetMenu by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val ids = remember(items) { items.mapTo(hashSetOf()) { it.id } }
    val valid = remember(chosen, ids) { chosen.intersect(ids) }
    val rows = remember(items, query) { items.filter { it.name.contains(query.trim(), ignoreCase = true) } }
    val target = groups.firstOrNull { it.id == targetId }
    val invalidated = valid.size != chosen.size
    val wouldMove = target != null && items.any { it.id in valid && it.queueGroupId != target.id }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mover vários downloads") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${chosen.size} selecionados · até $MAX_QUEUE_BATCH_MOVE por vez")
                if (invalidated) TextButton(onClick = { chosen = valid }) {
                    Text("Atualizar seleção: alguns downloads mudaram")
                }
                OutlinedTextField(query, { query = it.take(120) }, label = { Text("Buscar pelo nome") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Box {
                    TextButton(onClick = { targetMenu = true }, enabled = enabled) {
                        Text(target?.name ?: "Escolher fila de destino")
                    }
                    DropdownMenu(expanded = targetMenu, onDismissRequest = { targetMenu = false }) {
                        groups.forEach { group ->
                            DropdownMenuItem(text = {
                                Text(if (group.held) "${group.name} · inícios suspensos" else group.name)
                            }, onClick = { targetId = group.id; targetMenu = false })
                        }
                    }
                }
                if (rows.isEmpty()) Text("Nenhum download elegível encontrado.")
                LazyColumn(Modifier.heightIn(max = 240.dp)) {
                    items(rows, key = { it.id }) { item ->
                        val marked = item.id in valid
                        Row(Modifier.fillMaxWidth().toggleable(marked,
                            enabled = enabled && (marked || chosen.size < MAX_QUEUE_BATCH_MOVE), role = Role.Checkbox,
                            onValueChange = { selected ->
                                chosen = if (selected) chosen + item.id else chosen - item.id
                            }), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(marked, onCheckedChange = null)
                            Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && !invalidated && wouldMove,
                onClick = { target?.let { onMove(valid, it) } }) { Text("Mover selecionados") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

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
    AlertDialog(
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
    fun pickTime(value: Int, change: (Int) -> Unit) {
        android.app.TimePickerDialog(context, { _, h, m -> change(h * 60 + m) },
            value / 60, value % 60, DateFormat.is24HourFormat(context)).show()
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Janela semanal de início") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Novos downloads da fila ${group.name} só começam nos dias e horários selecionados. Os ativos não param no fim da janela.")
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
                if (group.window != null) TextButton(enabled = enabled, onClick = { onSave(null) }) {
                    Text("Remover janela")
                }
                if (days == 0 || start == end) Text("Selecione pelo menos um dia e horários diferentes.",
                    color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = enabled && days != 0 && start != end,
                onClick = { onSave(DownloadQueueWindow(days, start, end)) }) { Text("Salvar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransferCenterScreen(
    onBack: () -> Unit,
    scheduledOnly: Boolean = false,
    workspaceSelector: (@Composable (enabled: Boolean) -> Unit)? = null,
    isActive: Boolean = true,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext
    val store = remember(app) { DownloadStore(app) }
    val scope = rememberCoroutineScope()
    val snapshot by DownloadSnapshots.items.collectAsStateWithLifecycle()
    var retryClock by remember { mutableLongStateOf(0L) }
    var queueGroups by remember { mutableStateOf<List<DownloadQueueGroup>>(emptyList()) }
    var selectedQueueId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedQueue = queueGroups.firstOrNull { it.id == selectedQueueId }
    val groupsById = remember(queueGroups) { queueGroups.associateBy { it.id } }
    val view = remember(snapshot, retryClock, selectedQueue?.id, scheduledOnly) {
        val groupId = selectedQueue?.id.takeUnless { scheduledOnly }
        queueView(if (groupId == null) snapshot else snapshot.filter { it.queueGroupId == groupId }, System.currentTimeMillis())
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
    var filter by rememberSaveable { mutableStateOf<TransferBucket?>(null) }
    var loadVersion by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var schedulingFailed by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<TransferQueueSelection?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var preparingRetries by remember { mutableStateOf(false) }
    val retryReviewScope by rememberUpdatedState(
        if (isActive && !scheduledOnly) selectedQueue?.id.orEmpty() else null,
    )
    var showQueues by remember { mutableStateOf(false) }
    val queueTemplateActive by rememberUpdatedState(isActive && !scheduledOnly)
    var queueTemplateMenu by remember { mutableStateOf(false) }
    var pendingQueueTemplateExport by rememberSaveable { mutableStateOf<String?>(null) }
    var queueTemplatePreview by remember { mutableStateOf<DownloadQueueTemplate?>(null) }
    var queueTemplateBundlePreview by remember { mutableStateOf<List<DownloadQueueTemplate>?>(null) }
    var pendingTemplateBundleExport by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(isActive, scheduledOnly) {
        if (!isActive || scheduledOnly) {
            queueTemplateBundlePreview = null
            pendingTemplateBundleExport = null
            queueTemplateMenu = false
            pendingQueueTemplateExport = null
            queueTemplatePreview = null
        }
    }
    var editQueueName by remember { mutableStateOf<QueueNameEdit?>(null) }
    var editQueueScheduling by remember { mutableStateOf<DownloadQueueGroup?>(null) }
    var editQueueWindow by remember { mutableStateOf<DownloadQueueGroup?>(null) }
    var queueToDelete by remember { mutableStateOf<DownloadQueueGroup?>(null) }
    var downloadToMove by remember { mutableStateOf<DownloadItem?>(null) }
    var batchMoveOpen by remember { mutableStateOf(false) }
    var pauseHostScope by remember { mutableStateOf<TransferHostPauseScope?>(null) }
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
                val groups = if (scheduledOnly) emptyList() else store.downloadQueues()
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
        if (selection?.reviewedRetries != null &&
            (!isActive || loadFailed || selectedQueue?.id != selection.reviewedQueue?.id)) return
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
                            } else if (selection.reviewedRetries != null) {
                                applyReviewedTransferRetries(
                                    selection.reviewedRetries, retry = { store.retryReviewedTransfer(it) },
                                    schedule = { DownloadScheduling.schedule(app) },
                                )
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

    fun executeQueue(requestWake: Boolean = false, refreshDownloads: Boolean = true, operation: () -> Unit) {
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
                        withContext(Dispatchers.IO) { operation() }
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
                                if (refreshDownloads) DownloadSnapshots.items.value = store.all()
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
    fun handleQueueTemplateFile(problem: String, operation: suspend () -> Unit) {
        if (!queueTemplateActive || busy) return
        busy = true
        notice = null
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice = problem
            } finally {
                busy = false
            }
        }
    }
    val importQueueTemplate = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) handleQueueTemplateFile("O arquivo não é um modelo de fila do ReiVex válido (até 4 KiB).") {
            val template = withContext(Dispatchers.IO) {
                requireNotNull(app.contentResolver.openInputStream(uri)).use(DownloadQueueTemplateCodec::decode)
            }
            if (queueTemplateActive) queueTemplatePreview = template
        }
    }
    val exportQueueTemplate = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val payload = pendingQueueTemplateExport
        pendingQueueTemplateExport = null
        if (uri != null && payload != null) handleQueueTemplateFile("Não foi possível salvar o modelo de fila.") {
            withContext(Dispatchers.IO) {
                requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { stream ->
                    stream.write(payload.toByteArray(Charsets.UTF_8))
                }
            }
            notice = "Modelo de fila salvo sem tarefas, links ou credenciais."
        }
    }
    val importTemplateBundle = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) handleQueueTemplateFile("O pacote de modelos não é válido.") {
            val templates = withContext(Dispatchers.IO) {
                requireNotNull(app.contentResolver.openInputStream(uri)).use(DownloadQueueTemplateCodec::decodeBundle)
            }
            if (queueTemplateActive) queueTemplateBundlePreview = templates
        }
    }
    val exportTemplateBundle = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val payload = pendingTemplateBundleExport
        pendingTemplateBundleExport = null
        if (uri != null && payload != null) handleQueueTemplateFile("Não foi possível salvar o pacote de modelos.") {
            withContext(Dispatchers.IO) {
                requireNotNull(app.contentResolver.openOutputStream(uri, "wt")).use {
                    it.write(payload.toByteArray(Charsets.UTF_8))
                }
            }
            notice = "Configurações das filas salvas. Nenhum download ou link foi exportado."
        }
    }
    BackHandler(enabled = isActive && busy) { /* Finishes the confirmed operation before leaving by Back. */ }

    Column(Modifier.fillMaxSize()) {
        VexScreenHeader(when {
            scheduledOnly -> "Downloads agendados"
            workspaceSelector != null -> "Downloads"
            else -> "Central da fila"
        }, subtitle = if (workspaceSelector != null) "Acompanhe a fila e encontre seus arquivos." else null,
            onBack = if (busy) null else onBack) {
            IconButton(onClick = { loadVersion++ }, enabled = !busy && !loading) {
                Icon(Icons.Default.Refresh, "Atualizar fila")
            }
            if (!scheduledOnly) Box {
                IconButton(onClick = { showMenu = true }, enabled = loaded && !loadFailed && !loading && !busy && !preparingRetries) {
                    Icon(Icons.Default.MoreVert, "Ações em lote")
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    TransferQueueAction.entries.forEach { action ->
                        val targets = view.availableActions.getValue(action)
                        DropdownMenuItem(text = { Text("${action.bulkLabel} (${targets.size})") },
                            enabled = targets.isNotEmpty(), onClick = {
                                showMenu = false
                                if (action == TransferQueueAction.RETRY) {
                                    val capturedScope = selectedQueue
                                    val capturedEntries = view.entries
                                    preparingRetries = true
                                    scope.launch {
                                        try {
                                            val reviewed = withContext(Dispatchers.Default) {
                                                val cancel = currentCoroutineContext()
                                                val ids = targets.toHashSet()
                                                val now = System.currentTimeMillis()
                                                capturedEntries.mapNotNull { entry ->
                                                    cancel.ensureActive()
                                                    if (entry.item.id in ids) ReviewedTransferRetry.from(entry.item.json, now)
                                                    else null
                                                }
                                            }
                                            if (retryReviewScope == capturedScope?.id.orEmpty() &&
                                                loaded && !loadFailed && !loading && !busy && pending == null) {
                                                if (reviewed.isEmpty()) notice = "Nenhuma falha está disponível para tentar novamente."
                                                else pending = TransferQueueSelection(action, reviewed.map { it.id }, reviewed, capturedScope)
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            notice = "Não foi possível revisar as falhas."
                                        } finally {
                                            preparingRetries = false
                                        }
                                    }
                                } else pending = TransferQueueSelection(action, targets)
                            })
                    }
                    DropdownMenuItem(text = { Text("Pausar por servidor") }, onClick = {
                        showMenu = false
                        val group = selectedQueue
                        if (group == null) notice = "Escolha uma fila específica antes de pausar por servidor."
                        else pauseHostScope = TransferHostPauseScope(group,
                            view.entries.filter { filter == null || it.bucket == filter }.map { it.item })
                    })
                }
            }
        }
        workspaceSelector?.invoke(!busy)
        if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                if (!scheduledOnly) item("queue-groups") {
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        VexSectionLabel("Filas de downloads",
                            "Uma fila com inícios suspensos deixa os downloads em andamento terminarem.")
                        Box {
                            TextButton(onClick = { showQueues = true }, enabled = queueControlsEnabled) {
                                Text(selectedQueue?.name ?: "Todas as filas")
                            }
                            DropdownMenu(expanded = showQueues, onDismissRequest = { showQueues = false }) {
                                DropdownMenuItem(text = { Text("Todas as filas") }, onClick = {
                                    selectedQueueId = null
                                    filter = null
                                    showQueues = false
                                })
                                queueGroups.forEach { group ->
                                    DropdownMenuItem(text = {
                                        Text(if (group.held) "${group.name} · inícios suspensos" else group.name,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }, onClick = {
                                        selectedQueueId = group.id
                                        filter = null
                                        showQueues = false
                                    })
                                }
                            }
                        }
                        TextButton(onClick = { editQueueName = QueueNameEdit(null) }, enabled = queueControlsEnabled) {
                            Text("Criar fila")
                        }
                        Box {
                            TextButton(enabled = isActive && queueControlsEnabled, onClick = { queueTemplateMenu = true }) {
                                Text("Modelos de fila")
                            }
                            DropdownMenu(expanded = isActive && queueTemplateMenu, onDismissRequest = { queueTemplateMenu = false }) {
                                DropdownMenuItem(text = { Text("Importar modelo") }, enabled = queueControlsEnabled, onClick = {
                                    queueTemplateMenu = false
                                    try { importQueueTemplate.launch(arrayOf("*/*")) }
                                    catch (_: android.content.ActivityNotFoundException) {
                                        notice = "Não há um seletor de arquivos disponível."
                                    }
                                })
                                DropdownMenuItem(text = { Text("Importar pacote de modelos") }, enabled = queueControlsEnabled, onClick = {
                                    queueTemplateMenu = false
                                    try { importTemplateBundle.launch(arrayOf("*/*")) }
                                    catch (_: android.content.ActivityNotFoundException) {
                                        notice = "Não há um seletor de arquivos disponível."
                                    }
                                })
                                DropdownMenuItem(text = { Text("Exportar modelos das filas personalizadas") },
                                    enabled = queueControlsEnabled && queueGroups.size > 1, onClick = {
                                        queueTemplateMenu = false
                                        handleQueueTemplateFile("Não há modelos de filas personalizadas disponíveis.") {
                                            val payload = withContext(Dispatchers.IO) {
                                                DownloadQueueTemplateCodec.encodeBundle(store.downloadQueueTemplates()).toString(Charsets.UTF_8)
                                            }
                                            if (!queueTemplateActive) return@handleQueueTemplateFile
                                            pendingTemplateBundleExport = payload
                                            try { exportTemplateBundle.launch("reivex-modelos-filas.json") }
                                            catch (_: android.content.ActivityNotFoundException) {
                                                pendingTemplateBundleExport = null
                                                notice = "Não há um seletor de arquivos disponível."
                                            }
                                        }
                                    })
                                val group = selectedQueue?.takeUnless { it.id == DEFAULT_DOWNLOAD_QUEUE_GROUP_ID }
                                if (group != null) DropdownMenuItem(text = { Text("Exportar configuração desta fila") },
                                    enabled = queueControlsEnabled, onClick = {
                                        queueTemplateMenu = false
                                        handleQueueTemplateFile("Não foi possível preparar o modelo. Escolha uma fila disponível.") {
                                            val payload = withContext(Dispatchers.IO) {
                                                DownloadQueueTemplateCodec.encode(store.downloadQueueTemplate(group.id)).toString(Charsets.UTF_8)
                                            }
                                            if (!queueTemplateActive) return@handleQueueTemplateFile
                                            pendingQueueTemplateExport = payload
                                            try { exportQueueTemplate.launch("reivex-modelo-fila.json") }
                                            catch (_: android.content.ActivityNotFoundException) {
                                                pendingQueueTemplateExport = null
                                                notice = "Não há um seletor de arquivos disponível."
                                            }
                                        }
                                    })
                            }
                        }
                        if (queueGroups.size > 1 && view.entries.any {
                            (filter == null || it.bucket == filter) && canMoveDownloadInBatch(it.item.state)
                        }) {
                            TextButton(onClick = { batchMoveOpen = true }, enabled = queueControlsEnabled) {
                                Text("Mover vários downloads")
                            }
                        }
                        selectedQueue?.let { group ->
                            TextButton(enabled = queueControlsEnabled, onClick = { editQueueScheduling = group }) {
                                Text("Limite e prioridade da fila")
                            }
                            TextButton(enabled = queueControlsEnabled, onClick = { editQueueWindow = group }) {
                                Text(group.window?.summary() ?: "Janela semanal de início")
                            }
                            TextButton(enabled = queueControlsEnabled, onClick = {
                                executeQueue(requestWake = group.held) {
                                    store.setDownloadQueueHeld(group.id, !group.held)
                                }
                            }) { Text(if (group.held) "Liberar novos inícios" else "Suspender novos inícios") }
                            if (group.id != DEFAULT_DOWNLOAD_QUEUE_GROUP_ID) {
                                TextButton(onClick = { editQueueName = QueueNameEdit(group) }, enabled = queueControlsEnabled) {
                                    Text("Renomear fila")
                                }
                                TextButton(onClick = { queueToDelete = group }, enabled = queueControlsEnabled) {
                                    Text("Excluir fila")
                                }
                            }
                        }
                    }
                }
                item("summary") {
                    if (scheduledOnly) {
                        VexSectionLabel("Próximos horários",
                            "A lista mostra os horários definidos por você. Pausas e regras de rede continuam valendo.")
                    } else {
                        TransferQueueSummary(context, view, filter, change = { filter = it })
                    }
                }
                val rows = if (scheduledOnly) scheduledRows.map { it.second }
                    else view.entries.filter { filter == null || it.bucket == filter }
                if (rows.isEmpty()) item("empty") {
                    if (scheduledOnly) {
                        VexEmptyState("Nenhum download agendado",
                            "Para definir ou alterar um horário, abra o menu do item em Downloads e escolha Agendar início.")
                    } else {
                        VexEmptyState(if (filter == null) "Nenhum download na fila" else "Nenhum item neste estado",
                            if (filter == null) "Downloads concluídos e cancelados ficam no histórico de Downloads."
                            else "Selecione outro filtro para ver mais itens.")
                    }
                }
                items(rows, key = { "transfer:${it.item.id}" }) { entry ->
                    val member = groupsById[entry.item.queueGroupId]
                    TransferQueueCard(context, entry, view.sampledAt, queueControlsEnabled,
                        queueLabel = member?.let {
                            if (it.held) "${it.name} · inícios suspensos" else it.name
                        }.takeUnless { scheduledOnly },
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
    if (isActive) queueTemplatePreview?.let { template ->
        var name by remember(template) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { queueTemplatePreview = null },
            title = { Text("Importar modelo de fila") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val parallel = template.parallelLimit.takeIf { it > 0 }?.toString() ?: "Usar global"
                    val rate = template.rateKiB.takeIf { it > 0 }?.let { "$it KiB/s" } ?: "Sem limite adicional"
                    Text("Simultaneidade: $parallel")
                    Text("Prioridade: ${if (template.highPriority) "Alta" else "Normal"}")
                    Text("Velocidade: $rate")
                    Text("Janela semanal: ${template.window?.summary() ?: "Sem janela"}")
                    if (template.window != null) Text("Os horários seguem o fuso deste aparelho.")
                    Text("Será criada uma fila vazia, com inícios suspensos. Nenhum download será importado ou iniciado.")
                    OutlinedTextField(name, { name = it.take(40) }, label = { Text("Nome da nova fila") },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = queueControlsEnabled && name.isNotBlank(), onClick = {
                    val cleanName = name.trim()
                    queueTemplatePreview = null
                    executeQueue(requestWake = false, refreshDownloads = false) {
                        store.createDownloadQueueFromTemplate(cleanName, template)
                    }
                }) { Text("Criar fila suspensa") }
            },
            dismissButton = { TextButton(onClick = { queueTemplatePreview = null }) { Text("Cancelar") } },
        )
    }
    if (queueTemplateActive) queueTemplateBundlePreview?.let { templates ->
        val templateCount = templates.size
        AlertDialog(
            onDismissRequest = { queueTemplateBundlePreview = null },
            title = { Text("Importar $templateCount modelos de fila") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Serão criadas filas novas, vazias e com inícios suspensos. Nada será restaurado ou iniciado na fila de downloads.")
                    if (templates.any { it.window != null }) Text("Os horários seguem o fuso deste aparelho.")
                    LazyColumn(Modifier.heightIn(max = 200.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(templates.size) { index ->
                            val template = templates[index]
                            val parallel = template.parallelLimit.takeIf { it > 0 }?.toString() ?: "Global"
                            val rate = template.rateKiB.takeIf { it > 0 }?.let { "$it KiB/s" } ?: "Sem limite adicional"
                            val priority = if (template.highPriority) "alta" else "normal"
                            Text("${index + 1}. Simultâneos: $parallel · Velocidade: $rate · Prioridade: $priority\n" +
                                (template.window?.summary() ?: "Sem janela semanal"))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = queueControlsEnabled, onClick = {
                    queueTemplateBundlePreview = null
                    executeQueue(requestWake = false, refreshDownloads = false) {
                        store.createDownloadQueuesFromTemplates(templates)
                    }
                }) { Text("Criar filas suspensas") }
            },
            dismissButton = { TextButton(onClick = { queueTemplateBundlePreview = null }) { Text("Cancelar") } },
        )
    }
    editQueueName?.let { edit ->
        var name by remember(edit) { mutableStateOf(edit.group?.name.orEmpty()) }
        AlertDialog(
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
        AlertDialog(onDismissRequest = { editQueueScheduling = null }, title = { Text(group.name) },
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
        AlertDialog(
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
        AlertDialog(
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
        BatchQueueMoveDialog(eligible, queueGroups, queueControlsEnabled,
            onDismiss = { batchMoveOpen = false },
            onMove = { ids, group ->
                batchMoveOpen = false
                executeQueue(requestWake = !group.held) { store.assignDownloadQueues(ids, group.id) }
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
        AlertDialog(onDismissRequest = { pending = null }, title = { Text(confirmation.action.bulkLabel) },
            text = {
                val scopeQueue = if (confirmation.reviewedRetries == null) selectedQueue else confirmation.reviewedQueue
                val scopeLabel = scopeQueue?.let { "na fila ${it.name}" } ?: "em todas as filas"
                Text("${confirmation.ids.size} itens $scopeLabel, não apenas no filtro de estado atual. $explanation")
            },
            confirmButton = { TextButton(onClick = { pending = null; execute(confirmation) },
                enabled = !loadFailed && !loading && !busy && confirmation.ids.isNotEmpty() &&
                    (confirmation.reviewedRetries == null ||
                        (isActive && selectedQueue?.id == confirmation.reviewedQueue?.id))) { Text("Confirmar") } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Cancelar") } })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransferQueueSummary(
    context: Context,
    view: TransferQueueView,
    filter: TransferBucket?,
    change: (TransferBucket?) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        VexSectionLabel("Velocidade total")
        Text(if (view.speed > 0) "${Formatter.formatShortFileSize(context, view.speed)}/s" else "Sem velocidade medida",
            style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = filter == null, onClick = { change(null) },
                label = { Text("Todos (${view.entries.size})") })
            TransferBucket.entries.forEach { bucket ->
                FilterChip(selected = filter == bucket, onClick = { change(bucket) },
                    label = { Text("${bucket.label} (${view.counts.getOrDefault(bucket, 0)})") })
            }
        }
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
    val speed = item.json.optLong("speed").takeIf { item.state == "DOWNLOADING" && it > 0L }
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
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(item.name.ifBlank { "Download sem nome" }, style = MaterialTheme.typography.titleMedium,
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
            if (speed != null) append(" · ${Formatter.formatShortFileSize(context, speed)}/s")
        }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (entry.bucket == TransferBucket.RUNNING) {
            val percent = downloadPercent(item)
            if (percent != null) {
                LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            } else LinearProgressIndicator(Modifier.fillMaxWidth())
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
    }
}
