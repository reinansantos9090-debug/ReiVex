package com.reivex.browser.torrent

import com.reivex.browser.ui.components.VexAlertDialog
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class TorrentPublicReferenceExportAction(
    val enabled: Boolean,
    val open: () -> Unit,
    val result: Pair<Boolean, String>?,
)

@Composable
internal fun rememberTorrentPublicReferenceExport(
    queue: TorrentQueue,
    jobs: List<TorrentJob>,
): TorrentPublicReferenceExportAction {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val eligible = remember(jobs) { jobs.mapNotNull { job -> job.publicReference()?.let { job to it } } }
    var choosing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptyMap<String, String>()) }
    // Keep the exact confirmed row revision through a configuration change while the picker is open.
    var pending by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri: Uri? ->
        val plan = TorrentPublicReferenceReceipt.thaw(pending)
        pending = arrayListOf()
        if (uri != null && plan == null) {
            result = false to "Não foi possível recuperar a seleção confirmada. Nenhuma referência foi gravada."
        }
        if (uri != null && plan != null) {
            busy = true
            scope.launch {
                try {
                    val bytes = queue.publicReferencesForExport(plan)
                        ?: throw ReferencesChanged()
                    if (uri.scheme != "content") throw IOException()
                    withContext(Dispatchers.IO) {
                        val output = resolver.openOutputStream(uri, "w") ?: throw IOException()
                        output.use { it.write(bytes) }
                    }
                    result = true to "Referências públicas exportadas."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: ReferencesChanged) {
                    result = false to "A seleção mudou. Nenhuma referência foi gravada. Revise os torrents."
                } catch (_: Exception) {
                    result = false to "Não foi possível gravar as referências no local escolhido."
                } finally {
                    busy = false
                }
            }
        }
    }

    val action = TorrentPublicReferenceExportAction(!busy && pending.isEmpty(), {
        selected = emptyMap()
        result = null
        choosing = true
    }, result)
    if (!choosing) return action
    val included = eligible.mapNotNull { (job, receipt) ->
        receipt.stored.takeIf { selected[job.id] == it }?.let { job.id to it }
    }.toMap()
    val frozen = TorrentPublicReferenceReceipt.freeze(included)
    VexAlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text("Exportar referências públicas") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("O arquivo contém apenas hashes, mas eles podem identificar os torrents selecionados. Não é um backup: nomes, rastreadores, arquivos e progresso ficam de fora.")
                if (eligible.isEmpty()) {
                    Text("Nenhum torrent elegível. Apenas novos arquivos .torrent importados manualmente e marcados explicitamente como públicos podem ser exportados.")
                } else {
                    Text("${included.size} selecionados · até ${TorrentPublicReferenceReceipt.MAX_ROWS}")
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                        items(eligible, key = { (job, _) -> job.id }) { (job, receipt) ->
                            val token = receipt.stored
                            val checked = included[job.id] == token
                            val canSelect = checked || included.size < TorrentPublicReferenceReceipt.MAX_ROWS
                            Row(Modifier.fillMaxWidth().toggleable(checked, enabled = canSelect,
                                role = Role.Checkbox) { active ->
                                selected = if (active && canSelect) included + (job.id to token) else included - job.id
                            }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked, onCheckedChange = null)
                                Text(job.title)
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = { choosing = false }) { Text("Cancelar") } },
        confirmButton = {
            TextButton(enabled = frozen != null, onClick = {
                pending = frozen ?: return@TextButton
                choosing = false
                try {
                    picker.launch("reivex-referencias-torrent.txt")
                } catch (_: Exception) {
                    pending = arrayListOf()
                    result = false to "Não foi possível abrir o seletor de arquivos."
                }
            }) { Text("Escolher local") }
        },
    )
    return action
}

private class ReferencesChanged : Exception()
