package com.reivex.browser.torrent

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import com.reivex.browser.settings.SettingsHeader
import com.reivex.browser.settings.ReiVexSettingsStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

/** Keeps the reviewed input in memory when the activity is recreated, never in a saved-state bundle. */
internal class TorrentHandoffState : ViewModel() {
    var incoming by mutableStateOf<TorrentIncomingRequest?>(null)
}

class TorrentActivity : ComponentActivity() {
    companion object { const val EXTRA_SETTINGS = "com.reivex.browser.torrent.SETTINGS" }
    private val handoff by viewModels<TorrentHandoffState>()
    private var settings by mutableStateOf(false)
    private var creating by mutableStateOf(false)
    private var openedFromSettings = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null || intent.action == null) accept(intent)
        setContent {
            ReiVexComposeTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                        BackHandler(enabled = (settings && !openedFromSettings) || creating) {
                            if (creating) creating = false else settings = false
                        }
                        if (creating) VexScreenHeader("Criar torrent", onBack = { creating = false })
                        else if (settings) {
                            ReiVexSettingsStyle {
                                SettingsHeader("Configurações de torrent", onBack = {
                                    if (openedFromSettings) finish() else settings = false
                                })
                            }
                        } else VexScreenHeader("Torrents", onBack = { finish() }) {
                            if (Build.VERSION.SDK_INT >= 26) {
                                TextButton(onClick = { creating = true }) { Text("Criar") }
                                TextButton(onClick = { settings = true }) { Text("Configurações") }
                            }
                        }
                        if (Build.VERSION.SDK_INT < 26) Text("O motor de torrent requer Android 8 ou mais recente.",Modifier.padding(16.dp))
                        else {
                            val queue=remember { TorrentQueue.get(applicationContext) }
                            when {
                                creating -> TorrentCreationPane()
                                settings -> ReiVexSettingsStyle { TorrentSettings(queue) }
                                else -> {
                                    val incoming = handoff.incoming
                                    key(incoming) {
                                        TorrentList(queue, incoming) {
                                            if (handoff.incoming === incoming) handoff.incoming = null
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        accept(intent)
    }

    private fun accept(intent: Intent) {
        creating = false
        openedFromSettings = intent.action == null && intent.getBooleanExtra(EXTRA_SETTINGS,false)
        settings = openedFromSettings
        if (intent.action != Intent.ACTION_VIEW && intent.action != Intent.ACTION_SEND) return
        handoff.incoming = torrentIncomingRequest(intent)
        if (handoff.incoming != null) {
            intent.data = null
            intent.removeExtra(Intent.EXTRA_TEXT)
            intent.removeExtra(Intent.EXTRA_STREAM)
            intent.removeExtra(EXTRA_TORRENT_TRACKERS)
            intent.clipData = null
        }
    }
}

@Composable
private fun TorrentList(queue: TorrentQueue, incoming: TorrentIncomingRequest?, onDismiss: () -> Unit) {
    val context=LocalContext.current
    val jobs by queue.jobs.collectAsStateWithLifecycle()
    val options = remember { queue.readOptions() }
    val scope=rememberCoroutineScope()
    var magnet by remember { mutableStateOf("") }
    val indexed = (incoming as? TorrentIncomingRequest.Reference)?.value
    val incomingPreview = remember(indexed) { indexed?.let { identityOnlyMagnet(it.magnet) } }
    val incomingTrackers = remember(indexed) { indexed?.let { torrentMagnetInput(it.magnet)?.trackers?.size } ?: 0 }

    var pendingMagnet by remember { mutableStateOf<String?>(null) }
    var pendingFile by remember { mutableStateOf<Uri?>(null) }
    var requestedMagnetReview by remember { mutableStateOf<IndexedTorrentReference?>(null) }
    var magnetManifest by remember { mutableStateOf<TorrentManifest?>(null) }
    var magnetReviewError by remember { mutableStateOf<String?>(null) }
    var manifest by remember { mutableStateOf<TorrentManifest?>(null) }
    val selectedFiles = remember { mutableStateSetOf<Int>() }
    val highPriorityFiles = remember { mutableStateSetOf<Int>() }
    fun selectTorrentFile(index: Int, checked: Boolean) {
        if (checked) selectedFiles.add(index) else {
            selectedFiles.remove(index)
            highPriorityFiles.remove(index)
        }
    }
    var reviewError by remember { mutableStateOf<String?>(null) }
    var exportId by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<TorrentJob?>(null) }
    var peerDialogJob by remember { mutableStateOf<String?>(null) }
    var piecesDialogJob by remember { mutableStateOf<String?>(null) }
    var availabilityDialogJob by remember { mutableStateOf<String?>(null) }
    var localCheckJob by remember { mutableStateOf<String?>(null) }
    var seedLimitsJob by remember { mutableStateOf<String?>(null) }
    var trackerDialogJob by remember { mutableStateOf<String?>(null) }
    var trackerReview by remember { mutableStateOf<TorrentTrackerReview?>(null) }
    var trackerInput by remember { mutableStateOf("") }
    var trackerError by remember { mutableStateOf<String?>(null) }
    var trackerDialogGeneration by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun perform(failure: String, work: suspend () -> Unit) {
        if (busy) return
        busy=true; error=null
        scope.launch {
            try { work() }
            catch (e:CancellationException) { throw e }
            catch (_:Exception) { error=failure }
            finally { busy=false }
        }
    }
    fun loadTrackerReview(id: String, generation: Int) {
        trackerReview = null
        trackerError = null
        scope.launch {
            try {
                val result = queue.trackerReview(id)
                if (trackerDialogJob == id && trackerDialogGeneration == generation) trackerReview = result
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (trackerDialogJob == id && trackerDialogGeneration == generation)
                    trackerError = "Não foi possível ler os rastreadores deste torrent."
            }
        }
    }
    fun saveTrackerAction(id: String, generation: Int, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        trackerError = null
        scope.launch {
            try {
                action()
                val result = queue.trackerReview(id)
                if (trackerDialogJob == id && trackerDialogGeneration == generation) trackerReview = result
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (trackerDialogJob == id && trackerDialogGeneration == generation)
                    trackerError = when (failure) {
                        is java.io.IOException, is IllegalArgumentException -> failure.message?.take(160)
                        else -> null
                    } ?: "Não foi possível salvar esta alteração."
            } finally {
                busy = false
            }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { pendingFile=it }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val id=exportId; exportId=null
        if (uri!=null && id!=null) perform("Não foi possível salvar na pasta escolhida.") { queue.export(id,uri) }
    }
    LaunchedEffect(documentUri(incoming, pendingFile), options.mayDownload) {
        if (!options.mayDownload) return@LaunchedEffect
        val uri = documentUri(incoming, pendingFile) ?: return@LaunchedEffect
        manifest = null
        reviewError = null
        selectedFiles.clear()
        highPriorityFiles.clear()
        try {
            val parsed = queue.inspectDocument(uri)
            manifest = parsed
            selectedFiles.addAll(parsed.files.map { it.index })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            reviewError = "Não foi possível ler a lista de arquivos deste torrent."
        }
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(start=20.dp,end=20.dp,top=8.dp,bottom=24.dp),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        item(key = "add-torrent") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                VexSectionLabel("Adicionar torrent", "Cole um magnet ou InfoHash, ou escolha um arquivo .torrent.")
                Text(if (!options.mayDownload) "O download de torrents está desativado nas configurações."
                    else "Outros participantes podem ver seu endereço IP. O ReiVex pode enviar dados durante o download." +
                        if (options.seeding) " A semeadura após concluir está ativada." else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(incomingPreview ?: magnet, { magnet=it.take(MAX_TORRENT_MAGNET_CHARS) },
                    modifier=Modifier.fillMaxWidth(), label={Text("Magnet ou InfoHash")}, singleLine=true,
                    readOnly = incomingPreview != null, enabled=!busy && options.mayDownload)
                if (incoming === TorrentIncomingRequest.Rejected) {
                    Text("O aplicativo não enviou um link de torrent compatível. No app de origem, escolha um magnet ou uma fonte P2P.",
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onDismiss) { Text("Dispensar aviso") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    TextButton(enabled=incomingPreview == null && !busy && options.mayDownload && magnet.isNotBlank(),onClick={
                        val reviewed = reviewableTorrentMagnet(magnet, allowBareInfoHash = true)
                        if (reviewed == null) error = "Informe um magnet ou InfoHash válido."
                        else pendingMagnet = reviewed
                    }) { Text("Revisar link") }
                    TextButton(enabled=!busy && options.mayDownload,onClick={
                        runCatching { open.launch(arrayOf("application/x-bittorrent","application/octet-stream")) }
                            .onFailure { error="Não foi possível abrir o seletor de arquivos." }
                    }) { Text("Abrir arquivo .torrent") }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            }
        }
        items(jobs,key={it.id}) { job ->
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                Text(job.title,style=MaterialTheme.typography.titleMedium)
                Text(when(job.phase) {
                    TorrentPhase.QUEUED -> "Na fila"
                    TorrentPhase.DOWNLOADING -> "Baixando"
                    TorrentPhase.PAUSED -> "Pausado"
                    TorrentPhase.READY -> "Concluído, pronto para salvar"
                    TorrentPhase.SAVED -> "Salvo"
                    TorrentPhase.ERROR -> "Falha na transferência"
                }, style=MaterialTheme.typography.bodySmall,
                    color=if(job.phase==TorrentPhase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (job.total > 0L) {
                    LinearProgressIndicator(progress={ (job.downloaded.toDouble()/job.total).coerceIn(0.0,1.0).toFloat() },
                        modifier=Modifier.fillMaxWidth().padding(top = 4.dp))
                    Text(Formatter.formatShortFileSize(context,job.downloaded)+" de "+Formatter.formatShortFileSize(context,job.total),
                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(enabled = !busy, onClick = {
                    trackerDialogJob = job.id
                    trackerDialogGeneration++
                    trackerInput = ""
                    loadTrackerReview(job.id, trackerDialogGeneration)
                }) { Text("Rastreadores") }
                if (job.canEditSeedLimits) {
                    TextButton(enabled = !busy, onClick = { seedLimitsJob = job.id }) {
                        Text("Limites de semeadura deste torrent")
                    }
                }
                if (job.seedPending) {
                    Text(when {
                        job.seedFinishing -> "Encerrando semeadura"
                        job.seedingNow -> "Semeando • " + Formatter.formatShortFileSize(context, job.uploadRate.toLong()) + "/s"
                        else -> "Semeadura na fila"
                    }, style=MaterialTheme.typography.bodySmall)
                    TextButton(enabled = !busy && !job.seedFinishing, onClick = {
                        perform("Não foi possível parar a semeadura.") { queue.stopSeed(job.id) }
                    }) { Text("Parar semeadura") }
                }
                if (job.phase == TorrentPhase.DOWNLOADING || job.seedingNow) {
                    TextButton(onClick = { peerDialogJob = job.id }) { Text("Pares conectados") }
                    TextButton(onClick = { piecesDialogJob = job.id }) { Text("Peças verificadas") }
                    TextButton(onClick = { availabilityDialogJob = job.id }) { Text("Disponibilidade das peças") }
                }
                if (job.canInspectLocalPieces && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    TextButton(enabled = !busy, onClick = { localCheckJob = job.id }) { Text("Verificar peças locais (v1)") }
                }
                if (job.rate>0) Text(Formatter.formatShortFileSize(context,job.rate.toLong())+"/s",
                    style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if (job.error.isNotBlank()) Text(job.error,color=MaterialTheme.colorScheme.error)
                when(job.phase) {
                    TorrentPhase.QUEUED,TorrentPhase.DOWNLOADING -> TextButton(enabled=!busy,onClick={
                        perform("Não foi possível pausar.") {queue.pause(job.id)}
                    }){Text("Pausar")}
                    TorrentPhase.PAUSED,TorrentPhase.ERROR -> TextButton(enabled=!busy && options.mayDownload,onClick={
                        perform("Não foi possível retomar.") {queue.resume(job.id)}
                    }){Text("Retomar")}
                    TorrentPhase.READY -> TextButton(enabled=!busy,onClick={
                        exportId=job.id
                        runCatching { export.launch(null) }.onFailure { exportId=null;error="Não foi possível abrir o seletor de pastas." }
                    }){Text("Salvar arquivos em uma pasta")}
                    TorrentPhase.SAVED -> Unit
                }
                if (job.phase !in setOf(TorrentPhase.DOWNLOADING, TorrentPhase.QUEUED)) {
                    TextButton(enabled = !busy, onClick = { removing = job }) {
                        Text(if (job.phase == TorrentPhase.SAVED) "Remover do histórico" else "Remover torrent")
                    }
                }
            }
        }
    }
    peerDialogJob?.let { id ->
        val current = jobs.firstOrNull { it.id == id && (it.phase == TorrentPhase.DOWNLOADING || it.seedingNow) }
        if (current != null) TorrentPeersDialog(queue.peerInspection, current, onDismiss = { peerDialogJob = null })
        else LaunchedEffect(id) { peerDialogJob = null }
    }
    piecesDialogJob?.let { id ->
        val current = jobs.firstOrNull { it.id == id && (it.phase == TorrentPhase.DOWNLOADING || it.seedingNow) }
        if (current != null) TorrentPiecesDialog(queue.pieceInspection, current, onDismiss = { piecesDialogJob = null })
        else LaunchedEffect(id) { piecesDialogJob = null }
    }
    availabilityDialogJob?.let { id ->
        val current = jobs.firstOrNull { it.id == id && (it.phase == TorrentPhase.DOWNLOADING || it.seedingNow) }
        if (current != null) TorrentPieceAvailabilityDialog(
            queue.peerInspection, current, onDismiss = { availabilityDialogJob = null },
        ) else LaunchedEffect(id) { availabilityDialogJob = null }
    }
    seedLimitsJob?.let { id ->
        val current = jobs.firstOrNull { it.id == id && it.canEditSeedLimits }
        if (current == null) LaunchedEffect(id) { seedLimitsJob = null }
        else TorrentTaskSeedLimitsDialog(
            id = id,
            limits = current.taskSeedLimits,
            busy = busy,
            onDismiss = { seedLimitsJob = null },
            onSave = { limits ->
                perform("Não foi possível salvar os limites de semeadura.") {
                    queue.setTaskSeedLimits(id, limits)
                    seedLimitsJob = null
                }
            },
        )
    }
    localCheckJob?.let { id ->
        var progress by remember(id) { mutableStateOf<Pair<Int, Int>?>(null) }
        var report by remember(id) { mutableStateOf<TorrentLocalReport?>(null) }
        var failure by remember(id) { mutableStateOf<String?>(null) }
        LaunchedEffect(id) {
            try {
                report = queue.verifyLocalPieces(id) { done, total ->
                    withContext(Dispatchers.Main.immediate) { progress = done to total }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (unavailable: TorrentLocalCheckUnavailable) {
                failure = unavailable.message ?: "A verificação local não está disponível."
            } catch (_: Exception) {
                failure = "Não foi possível examinar os arquivos locais deste torrent."
            }
        }
        val result = report
        AlertDialog(
            onDismissRequest = { localCheckJob = null },
            title = { Text("Verificar peças locais (v1)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Compara os dados temporários com os hashes v1, sem acessar a rede nem alterar arquivos.")
                    when {
                        result != null -> {
                            Text("Conferem: ${result.verified} de ${result.total}")
                            Text("Não conferem: ${result.different}")
                            Text("Sem dados suficientes: ${result.missing}")
                            if (result.different > 0)
                                Text("Uma peça incompleta também pode não conferir. A verificação não altera o progresso.")
                        }
                        failure != null -> Text(failure.orEmpty(), color = MaterialTheme.colorScheme.error)
                        else -> {
                            val sample = progress
                            if (sample == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                            else {
                                val (done, total) = sample
                                LinearProgressIndicator(progress = { done.toFloat() / total.coerceAtLeast(1) },
                                    modifier = Modifier.fillMaxWidth())
                                Text("$done de $total peças examinadas")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { localCheckJob = null }) {
                    Text(if (result == null && failure == null) "Cancelar" else "Fechar")
                }
            },
        )
    }
    trackerDialogJob?.let { id ->
        val current = jobs.firstOrNull { it.id == id }
        if (current == null) LaunchedEffect(id) { trackerDialogJob = null }
        else {
            LifecycleResumeEffect(id, queue) {
                val foregroundLease = queue.trackerInspection.open(id)
                onPauseOrDispose { queue.trackerInspection.close(foregroundLease) }
            }
            val reading by queue.trackerInspection.reviews.collectAsStateWithLifecycle()
            val activeReview = reading?.takeIf { it.lease.torrentId == id }
            var expired by remember(id, activeReview?.sampledAtNanos) { mutableStateOf(false) }
            LaunchedEffect(id, activeReview?.sampledAtNanos) {
                if (activeReview?.sampledAtNanos != null) {
                    delay(7_001L)
                    expired = true
                }
            }
            val live = if (expired) null else activeReview?.currentSnapshot()
            val associations = remember(trackerReview, activeReview?.lease, live) {
                val lease = activeReview?.lease
                val local = if (lease != null && live != null) trackerReview?.rows.orEmpty().mapNotNull { row ->
                    lease.keyFor(row.url)?.let { key -> row.url to key }
                }.toMap() else emptyMap()
                val firstByKey = live?.rows.orEmpty().mapNotNull { row ->
                    row.association?.let { key -> key to row }
                }.groupBy({ it.first }, { it.second })
                // An ambiguous mapping never attributes a failure to the wrong metadata row.
                local.mapNotNull { (url, key) -> firstByKey[key]?.singleOrNull()?.let { url to it } }.toMap()
            }
            val unlisted = remember(live, associations) {
                val displayed = associations.values.map { it.ordinal }.toSet()
                live?.rows.orEmpty().filterNot { it.ordinal in displayed }
            }
            AlertDialog(
                onDismissRequest = { trackerDialogJob = null; trackerInput = "" },
                title = { Text("Rastreadores do torrent") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("As alterações valem na próxima inicialização. Não reiniciam nem alteram uma transferência ativa.",
                            style = MaterialTheme.typography.bodySmall)
                        when (trackerReview?.privacy ?: TorrentPrivacy.UNKNOWN) {
                            TorrentPrivacy.UNKNOWN -> Text("A privacidade ainda não foi confirmada pelos metadados locais. Overrides ficam bloqueados; esta tela não busca metadados na rede.")
                            TorrentPrivacy.PRIVATE -> Text("Torrent privado confirmado. Os rastreadores embutidos são preservados e overrides não são aplicados.")
                            TorrentPrivacy.PUBLIC -> Text("Torrent público confirmado pelos metadados locais. Os rastreadores padrão globais continuam valendo.")
                        }
                        if (trackerReview == null && trackerError == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        trackerError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        trackerReview?.let { review ->
                            if (review.rows.isEmpty()) Text("Nenhum rastreador local para listar.",
                                style = MaterialTheme.typography.bodySmall)
                            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 220.dp)) {
                                items(review.rows, key = { "${it.origin}:${it.displayLabel}" }) { row ->
                                    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                        Text(row.displayLabel, style = MaterialTheme.typography.bodyMedium)
                                        Text(when (row.origin) {
                                            TorrentTrackerOrigin.EMBEDDED -> "Embutido · preservado"
                                            TorrentTrackerOrigin.GLOBAL_DEFAULT -> "Padrão global · gerenciado nas configurações"
                                            TorrentTrackerOrigin.USER_OVERRIDE -> if (review.privacy == TorrentPrivacy.PUBLIC)
                                                "Override deste torrent · próxima inicialização"
                                            else "Override salvo · não aplicado sem privacidade pública confirmada"
                                        }, style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        associations[row.url]?.let { status -> TrackerStatusText(status) }
                                        if (row.removable) TextButton(enabled = !busy, onClick = {
                                            saveTrackerAction(id, trackerDialogGeneration) { queue.removeTrackerOverride(id, row.url) }
                                        }) { Text("Remover override") }
                                    }
                                }
                                items(unlisted, key = { "native-${it.ordinal}" }) { status ->
                                    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                        Text("Rastreador ${status.ordinal}", style = MaterialTheme.typography.bodyMedium)
                                        TrackerStatusText(status)
                                    }
                                }
                            }
                            if (activeReview?.inactive == true || (!current.seedPending && current.phase != TorrentPhase.DOWNLOADING))
                                Text("Sem transferência ativa para consultar.", style = MaterialTheme.typography.bodySmall)
                            else if (live == null) Text("Aguardando dados recentes do motor.", style = MaterialTheme.typography.bodySmall)
                            else if (live.omittedCount > 0) Text("Outros rastreadores não foram examinados.",
                                style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(
                                value = trackerInput,
                                onValueChange = { trackerInput = it.take(512) },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("URL de tracker") },
                                singleLine = true,
                                enabled = review.canAdd && options.mayDownload && !busy,
                            )
                        }
                    }
                },
                dismissButton = { TextButton(onClick = { trackerDialogJob = null; trackerInput = "" }) { Text("Fechar") } },
                confirmButton = { TextButton(
                    enabled = trackerReview?.canAdd == true && options.mayDownload && trackerInput.isNotBlank() && !busy,
                    onClick = {
                        val value = trackerInput
                        saveTrackerAction(id, trackerDialogGeneration) {
                            queue.addTrackerOverride(id, value)
                            trackerInput = ""
                        }
                    },
                ) { Text("Adicionar override") } },
            )
        }
    }
    removing?.let { job ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remover torrent?") },
            text = { Text(if (job.phase == TorrentPhase.SAVED) "O arquivo salvo na pasta escolhida será mantido."
                else "Os dados temporários deste torrent serão apagados.") },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancelar") } },
            confirmButton = { TextButton(onClick = {
                removing = null
                perform("Não foi possível remover o torrent.") { queue.remove(job.id) }
            }) { Text("Remover") } },
        )
    }
    val link = indexed?.magnet ?: pendingMagnet?.takeIf { incoming !is TorrentIncomingRequest.Document && pendingFile == null }
    val document = documentUri(incoming, pendingFile)
    val review = requestedMagnetReview?.takeIf { it.magnet == link && it.memberIndex == indexed?.memberIndex }
    fun dismissMagnet() {
        requestedMagnetReview = null
        magnetManifest = null
        magnetReviewError = null
        pendingMagnet = null
        onDismiss()
    }
    LaunchedEffect(review, options.mayDownload) {
        if (review == null || !options.mayDownload) return@LaunchedEffect
        magnetManifest = null
        magnetReviewError = null
        selectedFiles.clear()
        highPriorityFiles.clear()
        try {
            val checked = queue.inspectMagnet(review.magnet)
            val matched = incomingTorrentMembers(checked.files, review.memberIndex)
            if (review.memberIndex != null && matched.isEmpty()) {
                magnetReviewError = "O índice recebido não corresponde a um arquivo disponível neste torrent."
            } else {
                selectedFiles.addAll(matched.map { it.index })
                magnetManifest = checked
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            magnetReviewError = "Não foi possível obter a lista de arquivos pelos pares."
        }
    }
    if (!options.mayDownload && incoming != null && incoming !== TorrentIncomingRequest.Rejected) AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Downloads por torrent desativados") },
        text = { Text("Ative o suporte e o download nas configurações de torrent.") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
    if (options.mayDownload && link != null && review == null) {
        AlertDialog(onDismissRequest = ::dismissMagnet, title = { Text("Revisar torrent") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (indexed?.memberIndex != null)
                        "O aplicativo enviou um arquivo específico. Busque os metadados P2P para conferir antes de baixar. Os pares podem ver seu endereço IP."
                    else "Busque os metadados P2P para escolher os arquivos. Os pares podem ver seu endereço IP. Se preferir baixar todos, isso pode também enviar partes aos pares.")
                    indexed?.memberIndex?.let { Text("Índice de arquivo recebido: $it") }
                    if (indexed != null) Text(if (incomingTrackers == 0) "Nenhum rastreador compatível recebido."
                        else "Rastreadores compatíveis recebidos: $incomingTrackers")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = ::dismissMagnet) { Text("Cancelar") }
                    if (indexed?.memberIndex == null) TextButton(enabled = !busy, onClick = {
                        dismissMagnet()
                        perform("Não foi possível adicionar. Confira o magnet.") {
                            queue.enqueueMagnet(link)
                            magnet = ""
                        }
                    }) { Text("Baixar todos") }
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                requestedMagnetReview = IndexedTorrentReference(link, indexed?.memberIndex)
            }) { Text("Buscar arquivos") } })
    }
    if (options.mayDownload && (document != null || review != null)) {
        val parsed = if (review != null) magnetManifest else manifest
        val loadError = if (review != null) magnetReviewError else reviewError
        fun dismissReview() {
            if (review != null) dismissMagnet() else { pendingFile = null; onDismiss() }
        }
        AlertDialog(
            onDismissRequest = ::dismissReview,
            title = { Text(parsed?.title ?: "Revisar arquivos") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        loadError != null -> Text(loadError, color = MaterialTheme.colorScheme.error)
                        parsed == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        else -> {
                            val incomingIndex = review?.memberIndex
                            val available = if (incomingIndex == null) parsed.files else incomingTorrentMembers(parsed.files, incomingIndex)
                            val selectedBytes = available.filter { it.index in selectedFiles }.sumOf { it.length }
                            Text(if (incomingIndex == null) "Escolha os arquivos antes de iniciar. A conexão P2P pode compartilhar seu endereço IP."
                                else "Confira o arquivo escolhido no aplicativo de origem. Os demais não serão baixados separadamente.")
                            Text(if (incomingIndex == null) "${selectedFiles.size} de ${available.size} arquivos • ${Formatter.formatShortFileSize(context, selectedBytes)}"
                                else "Arquivo recebido • ${Formatter.formatShortFileSize(context, selectedBytes)}")
                            if (incomingIndex == null) TextButton(enabled = available.isNotEmpty(), onClick = {
                                if (selectedFiles.size == parsed.files.size) {
                                    selectedFiles.clear()
                                    highPriorityFiles.clear()
                                } else selectedFiles.addAll(parsed.files.map { it.index })
                            }) { Text(if (selectedFiles.size == parsed.files.size) "Desmarcar todos" else "Selecionar todos") }
                            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                                items(available, key = { it.index }) { file ->
                                    Row(
                                        Modifier.fillMaxWidth().clickable(enabled = incomingIndex == null) {
                                            selectTorrentFile(file.index, file.index !in selectedFiles)
                                        }.padding(vertical = 3.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = file.index in selectedFiles, enabled = incomingIndex == null,
                                            onCheckedChange = { checked ->
                                                if (incomingIndex == null) selectTorrentFile(file.index, checked)
                                            })
                                        Column(Modifier.weight(1f)) {
                                            Text(file.path, style = MaterialTheme.typography.bodyMedium)
                                            Text(Formatter.formatShortFileSize(context, file.length), style = MaterialTheme.typography.bodySmall)
                                            if (file.index in selectedFiles) TextButton(
                                                enabled = !busy,
                                                onClick = {
                                                    if (!highPriorityFiles.add(file.index)) highPriorityFiles.remove(file.index)
                                                },
                                            ) { Text(if (file.index in highPriorityFiles) "Prioridade: alta" else "Prioridade: normal") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            dismissButton = { TextButton(onClick = ::dismissReview) { Text("Cancelar") } },
            confirmButton = {
                TextButton(enabled = parsed != null && selectedFiles.isNotEmpty() &&
                    parsed.files.any { it.index in selectedFiles && it.length > 0L } && !busy, onClick = {
                    val checked = parsed ?: return@TextButton
                    val incomingIndex = review?.memberIndex
                    val chosen = if (incomingIndex != null) {
                        if (incomingTorrentMembers(checked.files, incomingIndex).singleOrNull()?.index != incomingIndex)
                            return@TextButton
                        setOf(incomingIndex)
                    } else selectedFiles.toSet()
                    val high = highPriorityFiles.filterTo(mutableSetOf()) { it in chosen }
                    perform("Não foi possível adicionar o torrent com os arquivos escolhidos.") {
                        if (review != null) queue.enqueueMagnet(review.magnet, selectedFiles = chosen,
                            expectedManifest = checked, highPriorityFiles = high)
                        else queue.enqueueDocument(checkNotNull(document), selectedFiles = chosen,
                            expectedDescriptorRevision = checked.descriptorRevision, highPriorityFiles = high)
                        magnet = ""
                        dismissReview()
                    }
                }) { Text("Baixar selecionados") }
            },
        )
    }
}

@Composable
private fun TorrentTaskSeedLimitsDialog(
    id: String,
    limits: TorrentTaskSeedLimits,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (TorrentTaskSeedLimits) -> Unit,
) {
    var ratio by remember(id) { mutableStateOf(limits.ratioPercent?.toString().orEmpty()) }
    var minutes by remember(id) { mutableStateOf(limits.minutes?.toString().orEmpty()) }
    val pending = TorrentTaskSeedLimits.fromFields(ratio, minutes)
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Limites de semeadura") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Os limites gerais continuam valendo. Deixe em branco para usar o limite geral.")
                Text("Salvar não inicia nem reativa a semeadura.")
                OutlinedTextField(
                    value = ratio, onValueChange = { ratio = it.take(6) }, enabled = !busy, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text("Proporção (%)") }, supportingText = { Text("1 a 10000. Exemplo: 100% é 1:1.") },
                )
                OutlinedTextField(
                    value = minutes, onValueChange = { minutes = it.take(6) }, enabled = !busy, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text("Tempo (minutos)") }, supportingText = { Text("1 a 10080 minutos.") },
                )
                if (pending == null) Text("Revise os valores ou deixe o campo em branco.",
                    color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancelar") } },
        confirmButton = { TextButton(enabled = pending != null && !busy, onClick = { pending?.let(onSave) }) {
            Text("Salvar limites")
        } },
    )
}

private fun documentUri(incoming: TorrentIncomingRequest?, pending: Uri?): Uri? = when (incoming) {
    is TorrentIncomingRequest.Document -> incoming.uri
    is TorrentIncomingRequest.Reference -> null
    else -> pending
}


@Composable
private fun TrackerStatusText(row: TorrentTrackerStatusRow) {
    var label = row.status.label
    if (row.previousReply && row.status != TorrentTrackerStatus.PREVIOUS_REPLY) label += " · Já respondeu antes"
    if (row.endpointsTruncated) label += " · Leitura parcial"
    Text(label, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
