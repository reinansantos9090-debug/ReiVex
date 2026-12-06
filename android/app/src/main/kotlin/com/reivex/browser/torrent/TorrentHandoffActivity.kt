package com.reivex.browser.torrent

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class TorrentFloatingIntakeState : ViewModel() {
    var intake by mutableStateOf<FloatingTorrentIntake?>(null)
}

internal class FloatingTorrentIntake(val request: TorrentIncomingRequest) {
    val reference = (request as? TorrentIncomingRequest.Reference)?.value?.let(::handoffTorrentReference)
    var manifest by mutableStateOf<TorrentManifest?>(null)
    var error by mutableStateOf<String?>(null)
    var submitting by mutableStateOf(false)
    var submitted by mutableStateOf(false)
}

/** Normal user-selected Android dialog activity; no drawing-over-apps permission. */
class TorrentHandoffActivity : ComponentActivity() {
    private val state by viewModels<TorrentFloatingIntakeState>()
    private var focused by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (state.intake == null) receive(intent)
        setFinishOnTouchOutside(false)
        setContent {
            ReiVexComposeTheme {
                state.intake?.let { item ->
                    key(item) { RenderHandoff(item) }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focused = hasFocus
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (state.intake?.submitting != true) receive(intent)
    }

    private fun receive(source: Intent) {
        val request = runCatching { torrentIncomingRequest(source) }.getOrNull() ?: TorrentIncomingRequest.Rejected
        state.intake = FloatingTorrentIntake(request)
        setIntent(Intent())
        source.data = null
        source.clipData = null
        source.replaceExtras(null as Bundle?)
    }

    @Composable
    private fun RenderHandoff(item: FloatingTorrentIntake) {
        val queue = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            TorrentQueue.get(applicationContext) else null
        val enabled = queue?.readOptions()?.mayDownload == true
        val request = item.request
        val reference = item.reference
        LaunchedEffect(focused, item) {
            if (!focused || queue == null || !enabled || request === TorrentIncomingRequest.Rejected ||
                (request is TorrentIncomingRequest.Reference && reference == null)) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                if (item.manifest != null || item.error != null || item.submitting || item.submitted)
                    return@repeatOnLifecycle
                try {
                    val manifest = when (request) {
                        is TorrentIncomingRequest.Reference -> queue.inspectMagnet(checkNotNull(reference).magnet)
                        is TorrentIncomingRequest.Document -> queue.inspectDocument(request.uri)
                        TorrentIncomingRequest.Rejected -> return@repeatOnLifecycle
                    }
                    if (handoffTorrentMembers(manifest, reference?.memberIndex).isEmpty()) {
                        item.error = if (reference?.memberIndex != null)
                            "O arquivo indicado pelo app de origem não existe neste torrent."
                        else "O torrent não contém arquivos válidos para baixar."
                    } else item.manifest = manifest
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    item.error = if (request is TorrentIncomingRequest.Document)
                        "Não foi possível ler este arquivo .torrent."
                    else "Não foi possível obter os metadados. Confira a rede, os pares e as regras de download."
                }
            }
        }
        LaunchedEffect(item.submitted) { if (item.submitted) finish() }
        BackHandler(enabled = item.submitting) { }
        val manifest = item.manifest
        val members = manifest?.let { handoffTorrentMembers(it, reference?.memberIndex) }.orEmpty()
        val error = when {
            request === TorrentIncomingRequest.Rejected || (request is TorrentIncomingRequest.Reference && reference == null) ->
                "O outro app não enviou um torrent válido."
            queue == null -> "O motor de torrent requer Android 8 ou mais recente."
            !enabled -> "Downloads por torrent estão desativados nas configurações."
            else -> item.error
        }
        TorrentHandoffContent(
            title = manifest?.title ?: (request as? TorrentIncomingRequest.Reference)?.titleHint ?: reference?.nameHint,
            identityMagnet = reference?.identityMagnet,
            identities = manifest?.identities.orEmpty(),
            trackerHosts = (reference?.trackerHosts.orEmpty() + manifest?.trackerHosts.orEmpty()).distinct(),
            memberIndex = reference?.memberIndex,
            fileName = members.singleOrNull()?.path?.substringAfterLast('/')?.let(::safeTorrentHandoffLabel),
            summary = if (members.isNotEmpty())
                "${members.size} arquivo(s) · " + Formatter.formatShortFileSize(this, members.sumOf { it.length }) else null,
            loading = error == null && (manifest == null || item.submitting),
            error = error, enabled = error == null && members.isNotEmpty() && !item.submitting && !item.submitted,
            cancelEnabled = !item.submitting && !item.submitted,
            cancel = { finish() }, submit = { start ->
                if (queue != null && manifest != null && members.isNotEmpty() && !item.submitting && !item.submitted) {
                    item.submitting = true
                    val selected = members.mapTo(linkedSetOf()) { it.index }
                    lifecycleScope.launch {
                        try {
                            // A committed tap must not be lost halfway through a durable queue write.
                            withContext(NonCancellable) {
                                when (request) {
                                    is TorrentIncomingRequest.Reference -> queue.enqueueMagnet(checkNotNull(reference).magnet,
                                        selectedFiles = selected, expectedManifest = manifest, startImmediately = start)
                                    is TorrentIncomingRequest.Document -> queue.enqueueDocument(request.uri,
                                        selectedFiles = selected, expectedDescriptorRevision = manifest.descriptorRevision,
                                        startImmediately = start)
                                    TorrentIncomingRequest.Rejected -> throw IllegalStateException("Missing validated torrent.")
                                }
                                item.submitted = true
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: TorrentDuplicateException) {
                            item.error = "Este torrent já está no ReiVex."
                        } catch (_: Exception) {
                            item.error = "Não foi possível adicionar o torrent. Abra-o novamente pelo app de origem."
                        } finally {
                            item.submitting = false
                        }
                    }
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TorrentHandoffContent(
    title: String?, identityMagnet: String?, identities: Set<TorrentIdentity>, trackerHosts: List<String>,
    memberIndex: Int?, fileName: String?, summary: String?, loading: Boolean, error: String?,
    enabled: Boolean, cancelEnabled: Boolean, cancel: () -> Unit, submit: (Boolean) -> Unit,
) {
    Surface(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Novo download por torrent", style = MaterialTheme.typography.titleLarge)
            title?.let { Text(safeTorrentHandoffLabel(it), maxLines = 2, overflow = TextOverflow.Ellipsis) }
            identityMagnet?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3,
                overflow = TextOverflow.Ellipsis) }
            if (identityMagnet == null && identities.isNotEmpty())
                Text(identities.joinToString("\n", transform = TorrentIdentity::storedValue),
                    style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (memberIndex != null) Text(fileName ?: "Arquivo recebido · índice $memberIndex",
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            summary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (trackerHosts.isNotEmpty()) Text("Rastreadores (${trackerHosts.size}): ${trackerHosts.joinToString()}",
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (enabled || !cancelEnabled) "Salvando na fila…" else "Buscando a lista de arquivos…",
                    style = MaterialTheme.typography.bodySmall)
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (error == null) Text("A busca usa a rede P2P. Os pares podem ver seu endereço IP.",
                style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(enabled = cancelEnabled, onClick = cancel) { Text("Cancelar") }
                TextButton(enabled = enabled, onClick = { submit(false) }) { Text("Adicionar") }
                Button(enabled = enabled, onClick = { submit(true) }) { Text("Iniciar") }
            }
        }
    }
}
