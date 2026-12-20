package com.reivex.browser.torrent

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal const val TORRENT_HANDOFF_FOCUS_GRACE_MILLIS = 750L

/** A regular translucent activity in the caller's flow, without system overlay permission. */
class TorrentHandoffActivity : ComponentActivity() {
    internal class Delivery(val request: TorrentHandoff?)

    internal var delivery by mutableStateOf(Delivery(null))
        private set
    private var resumed by mutableStateOf(false)
    private var focused by mutableStateOf(false)
    private var lookupGeneration by mutableIntStateOf(0)
    private var activeLookup: Job? = null
    private val focusHandler = Handler(Looper.getMainLooper())
    private val cancelWhenUnfocused = Runnable {
        if (!focused) cancelMetadataLookup()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        delivery = Delivery(torrentHandoffFromIntent(intent))
        setContent {
            ReiVexComposeTheme(transparentWindow = true) {
                val current = delivery
                key(current) {
                    TorrentHandoffPanel(
                        request = current.request, visible = resumed && focused,
                        lookupGeneration = lookupGeneration,
                        claimLookup = { claimMetadataLookup(current, it) },
                        releaseLookup = ::releaseMetadataLookup,
                        canInteract = { canInteractWith(current) },
                        queue = remember {
                            if (Build.VERSION.SDK_INT >= 26) TorrentQueue.get(applicationContext) else null
                        },
                        isCurrent = { delivery === current && !isFinishing && !isDestroyed },
                        close = { closeHandoff(current) },
                        chooseFiles = { chooseHandoffFiles(current) },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val request = torrentHandoffFromIntent(intent)
        val previous = delivery.request
        if (request != null && previous != null && previous.magnet == request.magnet &&
            previous.memberIndex == request.memberIndex && previous.displayTitle == request.displayTitle
        ) return
        cancelMetadataLookup()
        delivery = Delivery(request)
    }

    private fun canInteractWith(current: Delivery): Boolean =
        delivery === current && resumed && focused && !isFinishing && !isDestroyed

    /** A grace period never permits a new lookup; only a focused Activity can claim a lease. */
    internal fun claimMetadataLookup(current: Delivery, job: Job): Boolean {
        if (!canInteractWith(current) || current.request?.memberIndex == null ||
            activeLookup != null || !job.isActive
        ) return false
        activeLookup = job
        return true
    }

    internal fun releaseMetadataLookup(job: Job) {
        if (activeLookup !== job) return
        activeLookup = null
        focusHandler.removeCallbacks(cancelWhenUnfocused)
    }

    private fun cancelMetadataLookup() {
        focusHandler.removeCallbacks(cancelWhenUnfocused)
        val job = activeLookup
        activeLookup = null
        job?.cancel()
    }

    // Intent delivery and Compose disposal can happen on different main-thread turns.
    internal fun closeHandoff(current: Delivery) {
        if (delivery !== current) return
        cancelMetadataLookup()
        finish()
    }

    internal fun chooseHandoffFiles(current: Delivery) {
        if (delivery !== current) return
        val request = current.request ?: return
        if (request.memberIndex != null) return
        val magnet = request.magnet
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(magnet), this, TorrentActivity::class.java))
        closeHandoff(current)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        focused = hasWindowFocus()
        if (focused) lookupGeneration++
    }

    override fun onPause() {
        resumed = false
        cancelMetadataLookup()
        super.onPause()
    }

    override fun onDestroy() {
        cancelMetadataLookup()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (focused == hasFocus) return
        focused = hasFocus
        if (!resumed) return
        if (hasFocus) {
            focusHandler.removeCallbacks(cancelWhenUnfocused)
            if (activeLookup == null) lookupGeneration++
        } else if (activeLookup != null) {
            focusHandler.postDelayed(cancelWhenUnfocused, TORRENT_HANDOFF_FOCUS_GRACE_MILLIS)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TorrentHandoffPanel(
    request: TorrentHandoff?, visible: Boolean, queue: TorrentQueue?, isCurrent: () -> Boolean,
    lookupGeneration: Int, claimLookup: (Job) -> Boolean, releaseLookup: (Job) -> Unit,
    canInteract: () -> Boolean, close: () -> Unit, chooseFiles: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val options = remember(queue) { queue?.readOptions() }
    val input = remember(request) { request?.let { torrentMagnetInput(it.magnet) } }
    val index = request?.memberIndex
    var advancedExpanded by remember { mutableStateOf(false) }
    var manifest by remember { mutableStateOf<TorrentManifest?>(null) }
    var work by remember { mutableStateOf(false) }
    var lookupError by remember { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var lookupReport by remember { mutableStateOf<TorrentMetadataDiagnosis?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    // Metadata lookup announces this device's IP to trackers/DHT/peers, so
    // a deep link alone must not start it: the user taps "Buscar dados"
    // first. Keyed by request so a new link asks again.
    var lookupConsented by remember(request?.magnet, index) { mutableStateOf(false) }
    // A cancelled lookup may still be unwinding when a new focus/retry starts.
    var lookingUp by remember(lookupGeneration, retry, request) { mutableStateOf(false) }
    val allowed = options?.mayDownload == true
    val file = manifest?.files?.firstOrNull { it.index == index && it.length > 0 }
    val problem = when {
        queue == null -> "Downloads por torrent precisam do Android 8 ou superior."
        request == null || input == null -> "O aplicativo enviou um link de torrent inválido ou sem suporte."
        !allowed -> "O download por torrent está desativado nas configurações."
        else -> null
    }

    // The Activity owns the lookup lease and releases it synchronously on pause/close.
    // A focus gain during a live lease does not change this key or restart networking.
    LaunchedEffect(lookupGeneration, retry, request, lookupConsented) {
        if (request == null || index == null || problem != null || queue == null ||
            !lookupConsented || manifest != null || lookupError != null) return@LaunchedEffect
        val lookupJob = checkNotNull(currentCoroutineContext()[Job])
        if (!claimLookup(lookupJob)) return@LaunchedEffect
        lookingUp = true
        try {
            val checked = queue.inspectMagnet(request.magnet)
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) return@LaunchedEffect
            lookupReport = checked.previewDiagnosis
            if (checked.files.none { it.index == index && it.length > 0L })
                lookupError = "O arquivo indicado não existe nos metadados deste torrent."
            else manifest = checked
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (isCurrent()) {
                lookupReport = (error as? TorrentMetadataLookupFailure)?.diagnosis
                lookupError = torrentHandoffLookupMessage(error)
            }
        } finally {
            releaseLookup(lookupJob)
            lookingUp = false
        }
    }
    fun enqueue(start: Boolean) {
        if (!canInteract() || work || problem != null || request == null || queue == null) return
        if (index != null && file == null) return
        work = true
        actionError = null
        scope.launch {
            try {
                if (!canInteract()) return@launch
                val id = queue.enqueueMagnet(request.magnet,
                    selectedFiles = index?.let(::setOf), expectedManifest = manifest,
                    startImmediately = start, displayTitle = file?.path?.substringAfterLast('/') ?: request.displayTitle)
                if (!isCurrent()) return@launch
                if (start && !queue.hasScheduledImport(id))
                    actionError = "O torrent foi salvo, mas não foi agendado. Retome pela fila de torrents."
                else close()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: TorrentDuplicateException) {
                if (isCurrent()) actionError = "Este torrent já está no gerenciador."
            } catch (_: Exception) {
                if (isCurrent())
                    actionError = "Não foi possível adicionar o torrent. Confira as configurações e tente novamente."
            } finally {
                if (isCurrent()) work = false
            }
        }
    }
    BackHandler { if (!work) close() }
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = .56f))
            .windowInsetsPadding(WindowInsets.safeDrawing).padding(vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            Modifier.widthIn(max = 620.dp).fillMaxWidth(.84f),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column {
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Editor", style = MaterialTheme.typography.titleLarge)
                    if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error)
                    else if (input != null && request != null && options != null) {
                        val link = remember(input, index) { torrentHandoffEditorLink(input, index) }
                        TorrentEditorField("Link torrent", link, singleLine = true)
                        val title = file?.path?.substringAfterLast('/')?.let(::torrentHandoffDisplayTitle)
                            ?: manifest?.title?.let(::torrentHandoffDisplayTitle)
                            ?: request.displayTitle ?: "Torrent"
                        val size = remember(manifest, file, context) {
                            torrentHandoffEditorSize(manifest?.files.orEmpty(), file) {
                                Formatter.formatShortFileSize(context, it)
                            }
                        }
                        TorrentEditorField(if (size == null) "Nome" else "Nome • $size", title)
                        if (index == null) {
                            Text("Todos os arquivos do torrent.", style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = visible && !work, onClick = {
                                if (canInteract()) chooseFiles()
                            }) { Text("Escolher arquivos") }
                        } else if (file == null && lookupError == null && !lookupConsented) {
                            Text("Para mostrar o arquivo escolhido, o ReiVex precisa buscar os dados " +
                                "do torrent na rede. Nessa busca, rastreadores e pares podem ver seu IP.",
                                style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = visible && !work, onClick = {
                                if (canInteract()) lookupConsented = true
                            }) { Text("Buscar dados") }
                        } else if (file == null && lookupError == null) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (lookingUp)
                                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 3.dp)
                                Text(
                                    if (lookingUp) "Buscando dados do arquivo ${index + 1}…"
                                    else "Aguardando a busca dos dados do arquivo ${index + 1}.",
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        }
                        lookupError?.let {
                            Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                color = MaterialTheme.colorScheme.error)
                            TextButton(enabled = visible && !lookingUp, onClick = {
                                if (canInteract()) {
                                    lookupError = null
                                    lookupReport = null
                                    retry++
                                }
                            }) { Text("Buscar novamente") }
                        }
                        actionError?.let {
                            Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                color = MaterialTheme.colorScheme.error)
                        }
                        TextButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { advancedExpanded = !advancedExpanded },
                        ) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Avançado")
                                Text(if (advancedExpanded) "Recolher" else "Expandir")
                            }
                        }
                        if (advancedExpanded) {
                            lookupReport?.let {
                                Text(torrentMetadataTechnicalSummary(it), style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Limite de download: " + if (options.maxDownloadKiB > 0)
                                "${options.maxDownloadKiB} KiB/s" else "sem limite",
                                style = MaterialTheme.typography.bodySmall)
                            Text("Conexões por torrent: ${options.effectivePerTorrentConnections}",
                                style = MaterialTheme.typography.bodySmall)
                            if (index != null) Text("Arquivo selecionado: ${index + 1}",
                                style = MaterialTheme.typography.bodySmall)
                            if (input.trackers.isNotEmpty())
                                Text("Rastreadores no link: ${input.trackers.size}",
                                    style = MaterialTheme.typography.bodySmall)
                        }
                        Text("Os pares podem ver seu IP. O torrent pode enviar dados a outros participantes.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (problem == null && request != null) {
                    val ready = visible && !work && (index == null || file != null)
                    FlowRow(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    ) {
                        TextButton(enabled = ready, onClick = { enqueue(false) }) { Text("Adicionar") }
                        FlowRow(horizontalArrangement = Arrangement.End) {
                            TextButton(enabled = !work, onClick = close) { Text("Cancelar") }
                            TextButton(enabled = ready, onClick = { enqueue(true) }) { Text("Iniciar") }
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(enabled = !work, onClick = close) { Text("Fechar") }
                    }
                }
            }
        }
    }
}

@Composable
private fun TorrentEditorField(label: String, value: String, singleLine: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium,
            maxLines = if (singleLine) 1 else 3, overflow = TextOverflow.Ellipsis)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** Keep the approved source private: tracker URL queries may contain passkeys. This label is not re-enqueued. */
internal fun torrentHandoffEditorLink(input: TorrentMagnetInput, index: Int?): String = "magnet:?" +
    input.identities.joinToString("&") {
        val multihashPrefix = if (it.algorithm == "btmh") "1220" else ""
        "xt=urn:${it.algorithm}:$multihashPrefix${it.hex}"
    } + index?.let { "&so=$it" }.orEmpty()


/** Called only with positive selected members from the verified manifest. */
internal fun torrentHandoffEditorSize(
    files: List<TorrentMember>,
    selected: TorrentMember?,
    format: (Long) -> String,
): String? = selected?.let { "${format(it.length)} / ${format(files.sumOf(TorrentMember::length))}" }
