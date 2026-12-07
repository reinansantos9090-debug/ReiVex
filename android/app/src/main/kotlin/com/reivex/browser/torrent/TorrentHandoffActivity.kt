package com.reivex.browser.torrent

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.net.URI

/** A regular translucent activity in the caller's flow, without system overlay permission. */
class TorrentHandoffActivity : ComponentActivity() {
    internal class Delivery(val request: TorrentHandoff?)

    internal var delivery by mutableStateOf(Delivery(null))
        private set
    private var resumed by mutableStateOf(false)
    private var focused by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        delivery = Delivery(torrentHandoffFromIntent(intent))
        setContent {
            ReiVexComposeTheme(transparentWindow = true) {
                val current = delivery
                key(current) {
                    TorrentHandoffPanel(
                        request = current.request, visible = resumed && focused,
                        queue = remember {
                            if (Build.VERSION.SDK_INT >= 26) TorrentQueue.get(applicationContext) else null
                        },
                        isCurrent = { delivery === current },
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
        delivery = Delivery(torrentHandoffFromIntent(intent))
    }

    // Intent delivery and Compose disposal can happen on different main-thread turns.
    internal fun closeHandoff(current: Delivery) {
        if (delivery === current) finish()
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
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focused = hasFocus
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TorrentHandoffPanel(
    request: TorrentHandoff?, visible: Boolean, queue: TorrentQueue?, isCurrent: () -> Boolean,
    close: () -> Unit, chooseFiles: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val options = remember(queue) { queue?.readOptions() }
    val input = remember(request) { request?.let { torrentMagnetInput(it.magnet) } }
    val index = request?.memberIndex
    var manifest by remember { mutableStateOf<TorrentManifest?>(null) }
    var work by remember { mutableStateOf(false) }
    var lookupError by remember { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    // A cancelled lookup may still be unwinding when a new focus/retry starts.
    var lookingUp by remember(visible, retry, request) { mutableStateOf(false) }
    val allowed = options?.mayDownload == true
    val file = manifest?.files?.firstOrNull { it.index == index && it.length > 0 }
    val problem = when {
        queue == null -> "Downloads por torrent precisam do Android 8 ou superior."
        request == null || input == null -> "O aplicativo enviou um link de torrent inválido ou sem suporte."
        !allowed -> "O download por torrent está desativado nas configurações."
        else -> null
    }

    // An indexed handoff may fetch metadata only while its sheet is in the
    // foreground. A plain magnet waits for an explicit action; closing cancels a lookup.
    LaunchedEffect(visible, retry, request) {
        if (!isCurrent() || !visible || index == null || problem != null || queue == null ||
            request == null || manifest != null || lookupError != null) return@LaunchedEffect
        lookingUp = true
        try {
            val checked = queue.inspectMagnet(request.magnet)
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) return@LaunchedEffect
            if (checked.files.none { it.index == index && it.length > 0L })
                lookupError = "O arquivo indicado não existe nos metadados deste torrent."
            else manifest = checked
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            if (isCurrent())
                lookupError = if (error is TorrentMetadataDiscoveryUnavailable) error.message
                else "Não foi possível buscar os dados do arquivo. Verifique a conexão e tente novamente."
        } finally {
            lookingUp = false
        }
    }
    fun enqueue(start: Boolean) {
        if (!isCurrent() || work || !visible || problem != null || request == null || queue == null) return
        if (index != null && file == null) return
        work = true
        actionError = null
        scope.launch {
            try {
                if (!isCurrent()) return@launch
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
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .56f))
        .windowInsetsPadding(WindowInsets.safeDrawing).padding(20.dp), contentAlignment = Alignment.Center) {
        Surface(Modifier.widthIn(max = 520.dp).fillMaxWidth(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Baixar torrent", style = MaterialTheme.typography.headlineSmall)
                if (problem != null) Text(problem, color = MaterialTheme.colorScheme.error)
                else if (input != null && request != null) {
                    val title = manifest?.title?.let(::torrentHandoffDisplayTitle) ?: request.displayTitle ?: "Torrent"
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(input.identities.joinToString("\n") { "${it.algorithm.uppercase()}: ${it.hex}" },
                        style = MaterialTheme.typography.bodySmall)
                    val trackerHosts = remember(input) { input.trackers.mapNotNull { runCatching { URI(it).host }.getOrNull() }.distinct() }
                    if (trackerHosts.isNotEmpty())
                        Text("${input.trackers.size} rastreador(es) • ${trackerHosts.take(3).joinToString()}", style = MaterialTheme.typography.bodySmall)
                    if (index == null) Text("Todos os arquivos do torrent.")
                    if (index != null) {
                        if (file != null) Text(
                            "${torrentHandoffDisplayTitle(file.path.substringAfterLast('/')) ?: "Arquivo ${index + 1}"} • ${Formatter.formatShortFileSize(context, file.length)}",
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        else if (lookupError == null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                if (visible && lookingUp)
                                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                                Text(
                                    if (visible && lookingUp) "Buscando dados do arquivo ${index + 1}…"
                                    else "Aguardando a busca dos dados do arquivo ${index + 1}.",
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        }
                    }
                    Text("Os pares podem ver seu endereço IP. O torrent pode enviar dados a outros participantes.",
                        style = MaterialTheme.typography.bodySmall)
                    lookupError?.let {
                        Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            color = MaterialTheme.colorScheme.error)
                        TextButton(enabled = visible && !lookingUp, onClick = {
                            if (isCurrent()) {
                                lookupError = null
                                retry++
                            }
                        }) { Text("Buscar novamente") }
                    }
                    actionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
                FlowRow(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                    TextButton(enabled = !work, onClick = close) { Text(if (problem == null) "Cancelar" else "Fechar") }
                    if (problem == null && request != null) {
                        val ready = visible && !work && (index == null || file != null)
                        if (index == null) TextButton(enabled = ready, onClick = chooseFiles) { Text("Escolher arquivos") }
                        TextButton(enabled = ready, onClick = { enqueue(false) }) { Text("Adicionar") }
                        TextButton(enabled = ready, onClick = { enqueue(true) }) { Text("Iniciar") }
                    }
                }
            }
        }
    }
}
