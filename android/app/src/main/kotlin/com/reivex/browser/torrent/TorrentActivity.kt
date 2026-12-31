package com.reivex.browser.torrent

import com.reivex.browser.ui.components.VexAlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FactCheck
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexTransferCard
import com.reivex.browser.ui.components.VexTransferProgress
import com.reivex.browser.ui.components.VexSectionLabel
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import com.reivex.browser.settings.SettingsHeader
import com.reivex.browser.settings.ReiVexSettingsStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class TorrentActivity : ComponentActivity() {
    companion object { const val EXTRA_SETTINGS = "com.reivex.browser.torrent.SETTINGS" }
    private var incoming by mutableStateOf<Uri?>(null)
    private var settings by mutableStateOf(false)
    private var creating by mutableStateOf(false)
    private var openedFromSettings = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        accept(intent)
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
                                var showTorrentMenu by remember { mutableStateOf(false) }
                                IconButton(onClick = { creating = true }) { Icon(Icons.Default.Add, "Criar torrent") }
                                Box {
                                    IconButton(onClick = { showTorrentMenu = true }) {
                                        Icon(Icons.Default.MoreVert, "Opções de torrent")
                                    }
                                    DropdownMenu(expanded = showTorrentMenu, onDismissRequest = { showTorrentMenu = false }) {
                                        DropdownMenuItem(text = { Text("Configurações") }, leadingIcon = { Icon(Icons.Rounded.Settings, contentDescription = null) }, onClick = {
                                            showTorrentMenu = false
                                            settings = true
                                        })
                                    }
                                }
                            }
                        }
                        if (Build.VERSION.SDK_INT < 26) Text("O motor de torrent requer Android 8 ou mais recente.",Modifier.padding(16.dp))
                        else {
                            val queue=remember { TorrentQueue.get(applicationContext) }
                            when {
                                creating -> TorrentCreationPane()
                                settings -> ReiVexSettingsStyle { TorrentSettings(queue) }
                                else -> TorrentList(queue, incoming) { incoming = null }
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
        incoming = torrentIncomingIntent(intent)
        if (incoming != null) {
            intent.data = null
            intent.removeExtra(Intent.EXTRA_TEXT)
            intent.removeExtra(Intent.EXTRA_STREAM)
            intent.clipData = null
        }
    }
}

@Composable
private fun TorrentList(queue: TorrentQueue, incoming: Uri?, onDismiss: () -> Unit) {
    val context=LocalContext.current
    val jobs by queue.jobs.collectAsStateWithLifecycle()
    var jobFilter by rememberSaveable { mutableStateOf("Todos") }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    val referenceExport = rememberTorrentPublicReferenceExport(queue, jobs)
    val options = remember { queue.readOptions() }
    val scope=rememberCoroutineScope()
    var magnet by remember { mutableStateOf("") }
    var pendingMagnet by remember { mutableStateOf<String?>(null) }
    var pendingFile by remember { mutableStateOf<Uri?>(null) }
    var requestedMagnetReview by remember { mutableStateOf<IndexedTorrentReference?>(null) }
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
    var trackerDialogJob by remember { mutableStateOf<String?>(null) }
    var trackerReview by remember { mutableStateOf<TorrentTrackerReview?>(null) }
    var trackerInput by remember { mutableStateOf("") }
    var trackerError by remember { mutableStateOf<String?>(null) }
    var trackerDialogGeneration by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var commandNotice by remember { mutableStateOf<String?>(null) }
    var recheckJob by remember { mutableStateOf<String?>(null) }
    var pendingSeedBatch by remember { mutableStateOf<Set<String>?>(null) }
    var processingSeedBatch by remember { mutableStateOf(false) }
    val seedBatchStop = remember { MutableStateFlow(false) }
    val seedBatchStopRequested by seedBatchStop.collectAsStateWithLifecycle()
    val seedBatchProgressState = remember { MutableStateFlow<TorrentBatchSeedProgress?>(null) }
    val seedBatchProgress by seedBatchProgressState.collectAsStateWithLifecycle()
    val batchSeedEligible = remember(jobs, options) { jobs.filter { canRequestBatchSeed(it, options) } }
    val referenceDraft = rememberTorrentReferenceDraft(enabled = !busy && options.mayDownload) { draft ->
        magnet = draft
        error = null
    }
    fun perform(failure: String, work: suspend () -> Unit) {
        if (busy) return
        busy=true; error=null; commandNotice=null
        scope.launch {
            try { work() }
            catch (e:CancellationException) { throw e }
            catch (_:Exception) { error=failure }
            finally { busy=false }
        }
    }
    fun startSeedBatch(ids: Set<String>) {
        if (busy) return
        busy = true
        error = null
        commandNotice = null
        seedBatchStop.value = false
        seedBatchProgressState.value = TorrentBatchSeedProgress(ids.size, 0, 0)
        processingSeedBatch = true
        scope.launch {
            try {
                val result = queue.seedReadyBatch(ids,
                    stopRequested = { seedBatchStop.value },
                    onProgress = { seedBatchProgressState.value = it })
                commandNotice = buildString {
                    if (result.notChecked > 0) append("Lote interrompido. ")
                    append("${result.queued} na fila de semeadura; ${result.unavailable} indisponível(is).")
                    if (result.notChecked > 0) append(" ${result.notChecked} não verificado(s).")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível terminar a revisão do lote. As semeaduras já agendadas continuam."
            } finally {
                seedBatchProgressState.value = null
                processingSeedBatch = false
                busy = false
            }
        }
    }
    fun submitEngineCommand(id: String, command: TorrentEngineCommand) {
        perform("Não foi possível enviar o comando ao motor.") {
            val result = queue.requestEngineCommand(id, command)
            if (result == TorrentEngineResult.REQUESTED) commandNotice = when (command) {
                TorrentEngineCommand.RECHECK -> "Nova verificação solicitada. A reprodução parcial aguarda a conferência das peças."
                TorrentEngineCommand.ANNOUNCE -> "Anúncio solicitado. O envio respeita o intervalo do rastreador."
            } else error = result.message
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
        item(key = "torrent-filters") {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Todos", "Baixando", "Semeando").forEach { label ->
                    FilterChip(selected = jobFilter == label, onClick = { jobFilter = label },
                        label = { Text(label) })
                }
            }
        }
        item(key = "torrent-advanced-toggle") {
            TextButton(onClick = { advancedExpanded = !advancedExpanded }) {
                Text(if (advancedExpanded) "Ocultar avançado" else "Avançado")
            }
        }
        if (advancedExpanded || processingSeedBatch) item(key = "torrent-engine-actions") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (processingSeedBatch) {
                    seedBatchProgress?.let { progress ->
                        Text("Verificados: ${progress.checked} de ${progress.total} • ${progress.queued} agendados",
                            style = MaterialTheme.typography.bodySmall)
                        VexTransferProgress(progress.checked.toFloat() / progress.total.coerceAtLeast(1))
                    }
                    TextButton(enabled = !seedBatchStopRequested, onClick = { seedBatchStop.value = true }) {
                        Text(if (seedBatchStopRequested) "Parando após o item atual…" else "Parar revisão do lote")
                    }
                } else if (!options.seeding) Text("Ative a semeadura nas configurações para semear em lote.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else {
                    TextButton(enabled = !busy && batchSeedEligible.isNotEmpty(), onClick = {
                        pendingSeedBatch = batchSeedEligible.mapTo(linkedSetOf()) { it.id }
                    }) {
                        Icon(Icons.Rounded.Upload, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Semear em lote")
                    }
                    if (batchSeedEligible.isEmpty()) Text("Nenhum torrent concluído com dados temporários disponíveis.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                commandNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
        item(key = "add-torrent") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                VexSectionLabel("Adicionar torrent", "Cole um magnet ou InfoHash, ou escolha um arquivo .torrent.")
                Text(if (!options.mayDownload) "O download de torrents está desativado nas configurações."
                    else "Outros participantes podem ver seu endereço IP. O ReiVex pode enviar dados durante o download." +
                        if (options.seeding) " A semeadura após concluir está ativada." else "",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(magnet,{ magnet=it.take(MAX_TORRENT_MAGNET_CHARS) },modifier=Modifier.fillMaxWidth(),
                    label={Text("Magnet ou InfoHash")},singleLine=true,enabled=!busy && options.mayDownload)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    TextButton(enabled=!busy && options.mayDownload && magnet.isNotBlank(),onClick={
                        val reviewed = reviewableTorrentMagnet(magnet, allowBareInfoHash = true)
                        if (reviewed == null) error = "Informe um magnet ou InfoHash válido."
                        else pendingMagnet = reviewed
                    }) { Text("Revisar link") }
                    TextButton(enabled=!busy && options.mayDownload,onClick={
                        runCatching { open.launch(arrayOf("application/x-bittorrent","application/octet-stream")) }
                            .onFailure { error="Não foi possível abrir o seletor de arquivos." }
                    }) { Text("Abrir arquivo .torrent") }
                }
                if (busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("Aguarde…", style = MaterialTheme.typography.bodySmall)
                }
                error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
            }
        }
        if (advancedExpanded || referenceDraft.reading || referenceDraft.error != null || referenceExport.result != null)
        item(key = "public-torrent-references") {
            Column {
                TextButton(enabled = referenceExport.enabled, onClick = referenceExport.open) {
                    Text("Exportar referências públicas")
                }
                TextButton(enabled = referenceDraft.enabled, onClick = referenceDraft.open) {
                    Text(if (referenceDraft.reading) "Lendo referências…" else "Abrir arquivo de referências")
                }
                referenceDraft.error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                referenceExport.result?.let { (ok, message) ->
                    Text(message, style = MaterialTheme.typography.bodySmall, color =
                        if (ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                }
            }
        }
        items(jobs.filter { job -> when (jobFilter) {
            "Baixando" -> job.phase == TorrentPhase.DOWNLOADING
            "Semeando" -> job.seedingNow || job.seedPending
            else -> true
        } },key={it.id}) { job ->
            var detailsExpanded by remember(job.id) { mutableStateOf(false) }
            VexTransferCard {
                Text(job.title,style=MaterialTheme.typography.titleSmall)
                Text(when(job.phase) {
                    TorrentPhase.QUEUED -> job.mobilePayloadHold?.message ?: "Na fila"
                    TorrentPhase.DOWNLOADING -> "Baixando"
                    TorrentPhase.PAUSED -> "Pausado"
                    TorrentPhase.READY -> "Concluído, pronto para salvar"
                    TorrentPhase.SAVED -> "Salvo"
                    TorrentPhase.ERROR -> "Falha na transferência"
                }, style=MaterialTheme.typography.bodySmall,
                    color=if(job.phase==TorrentPhase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (job.total > 0L) {
                    VexTransferProgress((job.downloaded.toDouble() / job.total).toFloat())
                    Text(Formatter.formatShortFileSize(context,job.downloaded)+" de "+Formatter.formatShortFileSize(context,job.total),
                        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (job.seedPending) {
                    Text(if (job.seedingNow) "Semeando • " + Formatter.formatShortFileSize(context, job.uploadRate.toLong()) + "/s"
                        else "Semeadura na fila", style=MaterialTheme.typography.bodySmall)
                    TextButton(enabled = !busy, onClick = {
                        perform("Não foi possível parar a semeadura.") { queue.stopSeed(job.id) }
                    }) { Text("Parar semeadura") }
                }
                Box {
                    TextButton(onClick = { detailsExpanded = true }) { Text("Diagnóstico e rastreadores") }
                    DropdownMenu(expanded = detailsExpanded, onDismissRequest = { detailsExpanded = false }) {
                        DropdownMenuItem(text = { Text("Rastreadores") }, leadingIcon = { Icon(Icons.Rounded.Radar, contentDescription = null) }, enabled = !busy, onClick = {
                            detailsExpanded = false
                            trackerDialogJob = job.id
                            trackerDialogGeneration++
                            trackerInput = ""
                            loadTrackerReview(job.id, trackerDialogGeneration)
                        })
                        if (job.phase == TorrentPhase.DOWNLOADING || job.seedingNow) {
                            DropdownMenuItem(text = { Text("Pares conectados") }, leadingIcon = { Icon(Icons.Rounded.Group, contentDescription = null) }, onClick = {
                                detailsExpanded = false
                                peerDialogJob = job.id
                            })
                            DropdownMenuItem(text = { Text("Peças verificadas") }, leadingIcon = { Icon(Icons.Rounded.GridOn, contentDescription = null) }, onClick = {
                                detailsExpanded = false
                                piecesDialogJob = job.id
                            })
                            DropdownMenuItem(text = { Text("Disponibilidade das peças") }, leadingIcon = { Icon(Icons.Rounded.Equalizer, contentDescription = null) }, onClick = {
                                detailsExpanded = false
                                availabilityDialogJob = job.id
                            })
                        }
                        if (job.acceptsEngineCommand(TorrentEngineCommand.RECHECK)) {
                            DropdownMenuItem(text = { Text("Forçar nova verificação pelo motor") },
                                leadingIcon = { Icon(Icons.Rounded.Sync, contentDescription = null) }, enabled = !busy, onClick = {
                                    detailsExpanded = false
                                    recheckJob = job.id
                                })
                        }
                        if (job.acceptsEngineCommand(TorrentEngineCommand.ANNOUNCE)) {
                            DropdownMenuItem(text = { Text("Forçar anúncio ao rastreador") },
                                leadingIcon = { Icon(Icons.Rounded.Radar, contentDescription = null) }, enabled = !busy, onClick = {
                                    detailsExpanded = false
                                    submitEngineCommand(job.id, TorrentEngineCommand.ANNOUNCE)
                                })
                        }
                        if (job.canInspectLocalPieces && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            DropdownMenuItem(text = { Text("Verificar peças locais (v1)") }, leadingIcon = { Icon(Icons.Rounded.FactCheck, contentDescription = null) }, enabled = !busy, onClick = {
                                detailsExpanded = false
                                localCheckJob = job.id
                            })
                        }
                    }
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
    recheckJob?.let { id ->
        VexAlertDialog(
            onDismissRequest = { recheckJob = null },
            title = { Text("Forçar nova verificação?") },
            text = { Text("O motor confere as peças no disco. A reprodução parcial aguarda; peças inválidas podem ser baixadas novamente.") },
            confirmButton = { TextButton(onClick = {
                recheckJob = null
                submitEngineCommand(id, TorrentEngineCommand.RECHECK)
            }) { Text("Verificar") } },
            dismissButton = { TextButton(onClick = { recheckJob = null }) { Text("Cancelar") } },
        )
    }
    pendingSeedBatch?.let { ids ->
        VexAlertDialog(
            onDismissRequest = { pendingSeedBatch = null },
            title = { Text("Semear em lote?") },
            text = { Text("${ids.size} torrent(s) concluído(s) serão revisados. O motor verifica as peças antes do envio, " +
                "respeita os limites de semeadura e usa só os dados temporários locais. Seu IP pode aparecer aos pares. " +
                "Parar a revisão mantém as semeaduras que já foram agendadas.") },
            confirmButton = { TextButton(onClick = {
                pendingSeedBatch = null
                startSeedBatch(ids)
            }) { Text("Semear") } },
            dismissButton = { TextButton(onClick = { pendingSeedBatch = null }) { Text("Cancelar") } },
        )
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
        VexAlertDialog(
            shape = MaterialTheme.shapes.extraLarge,
            onDismissRequest = { localCheckJob = null },
            title = { Text("Verificar peças locais (v1)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Compara os dados temporários com os hashes v1, sem acessar a rede nem alterar arquivos.")
                    when {
                        result != null -> {
                            if (result.analyzed == 0) {
                                Text("Nenhuma peça inteira pôde ser examinada com esta seleção de arquivos.")
                            } else {
                                Text("Conferem: ${result.verified} de ${result.analyzed}")
                                Text("Não conferem: ${result.different}")
                                Text("Sem dados suficientes: ${result.missing}")
                            }
                            if (result.outsideSelection > 0) {
                                Text("Fora da seleção (não verificadas): ${result.outsideSelection}")
                                Text("Peças compartilhadas com um arquivo não selecionado também ficam fora da verificação.")
                            }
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
                                Text("$done de $total peças processadas")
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
        else VexAlertDialog(
            shape = MaterialTheme.shapes.extraLarge,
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
                                    if (row.removable) TextButton(enabled = !busy, onClick = {
                                        saveTrackerAction(id, trackerDialogGeneration) { queue.removeTrackerOverride(id, row.url) }
                                    }) { Text("Remover override") }
                                }
                            }
                        }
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
    removing?.let { job ->
        VexAlertDialog(
            shape = MaterialTheme.shapes.extraLarge,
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
    val incomingReference = incoming?.let { torrentHandoffReference(it.toString()) }
    val link = incomingReference?.magnet
        ?: pendingMagnet?.takeIf { incoming == null && pendingFile == null }
    val document = documentUri(incoming, pendingFile)
    val review = requestedMagnetReview?.takeIf { it.magnet == link && it.memberIndex == incomingReference?.memberIndex }
    val incomingMagnet = incoming?.scheme == "magnet"
    var magnetManifest by remember(review, incomingMagnet) { mutableStateOf<TorrentManifest?>(null) }
    var magnetReviewError by remember(review, incomingMagnet) { mutableStateOf<String?>(null) }
    fun dismissMagnet() {
        requestedMagnetReview = null
        magnetManifest = null
        magnetReviewError = null
        pendingMagnet = null
        onDismiss()
    }
    LaunchedEffect(review, incomingMagnet, options.mayDownload) {
        if (review == null || !options.mayDownload) return@LaunchedEffect
        magnetManifest = null
        magnetReviewError = null
        selectedFiles.clear()
        highPriorityFiles.clear()
        try {
            val checked = queue.inspectMagnet(review.magnet)
            val initialSelection = initialTorrentReviewSelection(checked.files, review.memberIndex,
                requireExplicitSelection = incomingMagnet)
            if (initialSelection == null) {
                magnetReviewError = "O índice recebido não corresponde a um arquivo disponível neste torrent."
            } else {
                selectedFiles.addAll(initialSelection)
                magnetManifest = checked
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            magnetReviewError = "Não foi possível obter a lista de arquivos pelos pares."
        }
    }
    if (!options.mayDownload && incoming != null) VexAlertDialog(
        shape = MaterialTheme.shapes.extraLarge,
        onDismissRequest = onDismiss,
        title = { Text("Downloads por torrent desativados") },
        text = { Text("Ative o suporte e o download nas configurações de torrent.") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
    if (options.mayDownload && link != null && review == null) {
        VexAlertDialog(onDismissRequest = ::dismissMagnet, title = { Text("Revisar torrent") },
            text = {
                Text(if (incomingReference?.memberIndex != null)
                    "O aplicativo enviou um arquivo específico. Busque os metadados P2P para conferir antes de baixar. Os pares podem ver seu endereço IP."
                else "Busque os metadados P2P para escolher os arquivos. Os pares podem ver seu endereço IP. Se preferir baixar todos, isso pode também enviar partes aos pares.")
            },
            dismissButton = {
                Row {
                    TextButton(onClick = ::dismissMagnet) { Text("Cancelar") }
                    if (incomingReference?.memberIndex == null) TextButton(enabled = !busy, onClick = {
                        dismissMagnet()
                        perform("Não foi possível adicionar. Confira o magnet.") {
                            queue.enqueueMagnet(link)
                            magnet = ""
                        }
                    }) { Text("Baixar todos") }
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                requestedMagnetReview = IndexedTorrentReference(link, incomingReference?.memberIndex)
            }) { Text("Buscar arquivos") } })
    }
    if (options.mayDownload && (document != null || review != null)) {
        val parsed = if (review != null) magnetManifest else manifest
        val loadError = if (review != null) magnetReviewError else reviewError
        fun dismissReview() {
            if (review != null) dismissMagnet() else { pendingFile = null; onDismiss() }
        }
        VexAlertDialog(
            shape = MaterialTheme.shapes.extraLarge,
            onDismissRequest = ::dismissReview,
            title = { Text(parsed?.title ?: "Revisar arquivos") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        loadError != null -> Text(loadError, color = MaterialTheme.colorScheme.error)
                        parsed == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        else -> {
                            val selectedBytes = parsed.files.filter { it.index in selectedFiles }.sumOf { it.length }
                            Text("Escolha os arquivos antes de iniciar. A seleção evita baixar os itens desmarcados. A conexão P2P pode compartilhar seu endereço IP.")
                            Text("${selectedFiles.size} de ${parsed.files.size} arquivos • ${Formatter.formatShortFileSize(context, selectedBytes)}")
                            TextButton(enabled = parsed.files.isNotEmpty(), onClick = {
                                if (selectedFiles.size == parsed.files.size) {
                                    selectedFiles.clear()
                                    highPriorityFiles.clear()
                                } else selectedFiles.addAll(parsed.files.map { it.index })
                            }) { Text(if (selectedFiles.size == parsed.files.size) "Desmarcar todos" else "Selecionar todos") }
                            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                                items(parsed.files, key = { it.index }) { file ->
                                    Row(
                                        Modifier.fillMaxWidth().clickable {
                                            selectTorrentFile(file.index, file.index !in selectedFiles)
                                        }.padding(vertical = 3.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = file.index in selectedFiles, onCheckedChange = { checked ->
                                            selectTorrentFile(file.index, checked)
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
                    val chosen = selectedFiles.toSet()
                    val high = highPriorityFiles.filterTo(mutableSetOf()) { it in chosen }
                    val checked = parsed ?: return@TextButton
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

private fun documentUri(incoming: Uri?, pending: Uri?): Uri? =
    if (incoming == null) pending else incoming.takeIf { it.scheme == "content" }
