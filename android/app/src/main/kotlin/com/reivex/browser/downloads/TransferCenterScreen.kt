package com.reivex.browser.downloads

import android.content.Context
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

private data class TransferQueueSelection(val action: TransferQueueAction, val ids: List<String>)
private data class TransferQueueEntry(val item: DownloadItem, val bucket: TransferBucket)
private data class TransferQueueView(
    val entries: List<TransferQueueEntry>,
    val nextActionAt: Long?,
    val sampledAt: Long,
    val availableActions: Map<TransferQueueAction, List<String>>,
)

private val queueActionLock = Mutex()

private fun DownloadItem.retryGuardUntil(): Long =
    transferRetryGuardUntil(state, json.optLong("nextAttempt"), json.optInt("lastHttpStatus"))

private fun queueView(items: List<DownloadItem>, now: Long): TransferQueueView {
    val actions = TransferQueueAction.entries.associateWith { mutableListOf<String>() }
    var nextActionAt: Long? = null
    val rows = buildList {
        items.forEach { item ->
            val state = item.state
            val bucket = TransferBucket.from(state, item.json.optLong("nextAttempt")) ?: return@forEach
            add(TransferQueueEntry(item, bucket))
            val guard = item.retryGuardUntil()
            if (guard > now) nextActionAt = minOf(nextActionAt ?: guard, guard)
            TransferQueueAction.entries.forEach { action ->
                if (action.accepts(state) && (action == TransferQueueAction.PAUSE || guard <= now)) {
                    actions.getValue(action).add(item.id)
                }
            }
        }
    }
    return TransferQueueView(rows, nextActionAt, now, actions)
}

@Composable
internal fun ScheduledDownloadsScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext
    val store = remember(app) { DownloadStore(app) }
    val snapshot by DownloadSnapshots.items.collectAsStateWithLifecycle()
    var retryClock by remember { mutableLongStateOf(0L) }
    val view = remember(snapshot, retryClock) { queueView(snapshot, System.currentTimeMillis()) }
    val scheduledRows = remember(view) {
        view.entries.mapNotNull { entry ->
            scheduledTransferStart(entry.item.state, entry.item.json.optLong("earliestStart"), view.sampledAt)
                ?.let { at -> at to entry }
        }.sortedBy { it.first }
    }
    val nextChange = listOfNotNull(view.nextActionAt, scheduledRows.firstOrNull()?.first).minOrNull()
    LaunchedEffect(nextChange, retryClock) {
        nextChange?.let { at ->
            // Only the nearest control becoming available needs a UI wake. No storage read.
            delay((at - System.currentTimeMillis()).coerceAtLeast(1L))
            retryClock = System.currentTimeMillis()
        }
    }
    var loadVersion by remember { mutableIntStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadFailed by remember { mutableStateOf(false) }
    val executor = rememberQueueActionExecutor(app, store)
    val busy = executor.busy
    val notice = executor.notice
    val schedulingFailed = executor.schedulingFailed

    // The transfer job and its worker already publish progress to DownloadSnapshots.
    // Read storage on entry or explicit refresh, not on another polling loop.
    LaunchedEffect(store, loadVersion) {
        loading = true
        loadFailed = false
        try {
            withContext(Dispatchers.IO) { DownloadSnapshots.items.value = store.all() }
            loaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadFailed = true
        } finally {
            loading = false
        }
    }

    fun execute(selection: TransferQueueSelection?) {
        if (loading) return
        executor.execute(selection) { refreshed ->
            if (refreshed) loaded = true
            loadFailed = !refreshed
        }
    }

    BackHandler(enabled = busy) { /* Finishes the confirmed operation before leaving by Back. */ }

    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Agendados") {
            IconButton(onClick = { loadVersion++ }, enabled = !busy && !loading) {
                Icon(Icons.Default.Refresh, "Atualizar agendamentos")
            }
        }
        if (loading || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (loadFailed) item("load-error") {
                VexEmptyState("Não foi possível atualizar os agendamentos",
                    if (loaded) "Os dados exibidos são da última leitura bem-sucedida." else "Tente consultar o armazenamento local novamente.",
                    action = { TextButton(onClick = { loadVersion++ }, enabled = !busy && !loading) { Text("Tentar novamente") } })
            }
            if (notice != null || schedulingFailed) item("notice") {
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            }
            if (loaded) {
                item("summary") {
                    VexSectionLabel("Próximos horários", "Pausas e regras de rede continuam valendo.")
                }
                if (scheduledRows.isEmpty()) item("empty") {
                    VexEmptyState("Nenhum download agendado",
                        "Em Downloads, abra o menu de um item e escolha Agendar início.")
                }
                items(scheduledRows, key = { "scheduled:${it.second.item.id}" }) { (_, entry) ->
                    TransferQueueCard(context, entry, view.sampledAt, loaded && !loadFailed && !loading && !busy) { action ->
                        execute(TransferQueueSelection(action, listOf(entry.item.id)))
                    }
                }
            }
        }
    }
}

private class QueueActionExecutor(
    private val app: Context,
    private val store: DownloadStore,
    private val scope: CoroutineScope,
) {
    var busy by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var schedulingFailed by mutableStateOf(false)
        private set

    fun dismissNotice() { notice = null }

    fun execute(selection: TransferQueueSelection?, onRefresh: (Boolean) -> Unit = {}) {
        if (busy) return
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
                            if (selection == null) {
                                DownloadScheduling.schedule(app)
                                null
                            } else applyTransferQueueAction(selection.ids, selection.action,
                                state = { id ->
                                    store.get(id)?.takeIf { selection.action == TransferQueueAction.PAUSE ||
                                        it.retryGuardUntil() <= System.currentTimeMillis() }?.state
                                }, control = store::control,
                                schedule = { DownloadScheduling.schedule(app) })
                        }
                        if (result == null || result.schedulingAttempted) {
                            schedulingFailed = result?.schedulingFailed == true
                        }
                        notice = if (result == null) "Ativação da fila solicitada ao Android."
                        else buildString {
                            append("${result.changed} atualizados")
                            if (result.skipped > 0) append(" · ${result.skipped} sem mudança confirmada")
                            if (result.failed > 0) append(" · ${result.failed} com falha ao verificar ou ajustar")
                            append(".")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (selection == null) schedulingFailed = true
                        notice = "Não foi possível concluir a solicitação."
                    } finally {
                        try {
                            withContext(Dispatchers.IO) { DownloadSnapshots.items.value = store.all() }
                            onRefresh(true)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            val refreshError = "Não foi possível atualizar a lista."
                            notice = notice?.let { "$it $refreshError" } ?: refreshError
                            onRefresh(false)
                        }
                    }
                }
            } finally {
                queueActionLock.unlock()
                busy = false
            }
        }
    }
}

@Composable
private fun rememberQueueActionExecutor(context: Context, store: DownloadStore): QueueActionExecutor {
    val scope = rememberCoroutineScope()
    return remember(context, store, scope) { QueueActionExecutor(context, store, scope) }
}

/** Global queue controls, independent of the active Downloads list filter. */
@Composable
internal fun TransferBulkActions(enabled: Boolean, snapshot: List<DownloadItem>) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val store = remember(app) { DownloadStore(app) }
    val executor = rememberQueueActionExecutor(app, store)
    var open by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<TransferQueueSelection?>(null) }
    var retryClock by remember { mutableLongStateOf(0L) }
    // No second storage observer. Compute eligibility from the caller's live list
    // only while the action menu is open.
    val view = remember(open, snapshot, retryClock) {
        if (open) queueView(snapshot, System.currentTimeMillis()) else null
    }
    LaunchedEffect(view?.nextActionAt) {
        view?.nextActionAt?.let {
            delay((it - System.currentTimeMillis()).coerceAtLeast(1L))
            retryClock = System.currentTimeMillis()
        }
    }
    BackHandler(enabled = executor.busy) { }
    Box {
        IconButton(onClick = { open = true }, enabled = enabled && !executor.busy) {
            Icon(Icons.Default.PlaylistPlay, "Ações da fila")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            TransferQueueAction.entries.forEach { action ->
                val targets = view?.availableActions?.get(action).orEmpty()
                DropdownMenuItem(text = { Text("${action.bulkLabel} (${targets.size})") },
                    enabled = enabled && targets.isNotEmpty(), onClick = {
                        open = false
                        pending = TransferQueueSelection(action, targets)
                    })
            }
        }
    }
    pending?.let { confirmation ->
        TransferQueueConfirmation(confirmation, enabled && !executor.busy,
            dismiss = { pending = null },
            confirm = { pending = null; executor.execute(confirmation) })
    }
    if (executor.busy) {
        AlertDialog(onDismissRequest = {}, title = { Text("Atualizando a fila") },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) }, confirmButton = {})
    } else executor.notice?.let { notice ->
        AlertDialog(onDismissRequest = executor::dismissNotice, title = { Text("Ações da fila") },
            text = {
                Text(if (executor.schedulingFailed)
                    "$notice A fila pode ter sido alterada, mas não foi possível solicitar a retomada ao Android."
                else notice)
            },
            confirmButton = {
                TextButton(onClick = executor::dismissNotice) { Text("Fechar") }
            },
            dismissButton = if (executor.schedulingFailed) {
                { TextButton(onClick = { executor.execute(null) }) { Text("Solicitar retomada") } }
            } else null)
    }
}

@Composable
private fun TransferQueueConfirmation(
    confirmation: TransferQueueSelection,
    enabled: Boolean,
    dismiss: () -> Unit,
    confirm: () -> Unit,
) {
    val explanation = when (confirmation.action) {
        TransferQueueAction.PAUSE -> "Interrompe os itens ainda elegíveis. Nenhum arquivo será apagado."
        TransferQueueAction.RESUME -> "Recoloca os pausados elegíveis na fila, mantendo agendamentos, esperas pendentes e regras de rede."
        TransferQueueAction.RETRY -> "Recoloca falhas na fila. Itens aguardando tentativa automática seguem o horário previsto. Falhas de integridade não serão reiniciadas."
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text(confirmation.action.bulkLabel) },
        text = { Text("${confirmation.ids.size} na fila inteira, não apenas no filtro atual. $explanation") },
        confirmButton = { TextButton(onClick = confirm, enabled = enabled) { Text("Confirmar") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancelar") } })
}

@Composable
private fun TransferQueueCard(
    context: Context,
    entry: TransferQueueEntry,
    now: Long,
    controlsEnabled: Boolean,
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
    val actionForState = TransferQueueAction.entries.firstOrNull { it.accepts(item.state) }
    val blockedRetry = item.retryGuardUntil() > now
    val nextAllowed = when (entry.bucket) {
        TransferBucket.RETRYING, TransferBucket.PAUSED -> maxOf(nextAttempt, earliest)
        TransferBucket.WAITING -> earliest
        TransferBucket.ATTENTION -> item.retryGuardUntil()
        TransferBucket.RUNNING -> 0L
    }.takeIf { it > now }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(item.name.ifBlank { "Download sem nome" }, style = MaterialTheme.typography.titleMedium,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(label, style = MaterialTheme.typography.bodyLarge)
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
                Text("Não antes de $date", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (stateDetail != null) Text(stateDetail, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (actionForState != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = controlsEnabled && !blockedRetry, onClick = { action(actionForState) }) { Text(actionForState.label) }
            }
        }
    }
}
