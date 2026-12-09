package com.reivex.browser.torrent

import com.reivex.browser.ui.components.VexAlertDialog
import android.content.ContentResolver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class TorrentReferenceDraftAction(
    val enabled: Boolean,
    val reading: Boolean,
    val error: String?,
    val open: () -> Unit,
)

@Composable
internal fun rememberTorrentReferenceDraft(
    enabled: Boolean,
    onApplyDraft: (String) -> Unit,
): TorrentReferenceDraftAction {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var choices by remember { mutableStateOf<List<TorrentReferenceDraftPolicy.Row>?>(null) }
    var selection by remember { mutableStateOf<TorrentReferenceDraftPolicy.Row?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            busy = false
            return@rememberLauncherForActivityResult
        }
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            error = "Escolha um arquivo de referências pelo seletor."
            busy = false
            return@rememberLauncherForActivityResult
        }
        busy = true
        scope.launch {
            try {
                val parsed = withContext(Dispatchers.IO) {
                    val context = currentCoroutineContext()
                    resolver.openInputStream(uri)?.use { stream ->
                        TorrentReferenceDraftPolicy.read(stream, context::ensureActive)
                    }
                }
                if (parsed == null) error = "Arquivo de referências inválido ou acima do limite."
                else {
                    selection = null
                    choices = parsed
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível ler o arquivo de referências."
            } finally {
                busy = false
            }
        }
    }
    val action = TorrentReferenceDraftAction(enabled && !busy && choices == null, busy, error) {
        if (enabled && !busy && choices == null) {
            error = null
            busy = true
            runCatching { picker.launch(arrayOf("text/plain")) }
                .onFailure {
                    busy = false
                    error = "Não foi possível abrir o seletor de arquivos."
                }
        }
    }
    val rows = choices ?: return action
    fun close() {
        choices = null
        selection = null
    }
    VexAlertDialog(
        onDismissRequest = ::close,
        title = { Text("Escolher referência") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Privacidade não verificada: apenas hashes. Substituir o texto do campo Magnet não inicia downloads nem busca metadados.")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp).selectableGroup()) {
                    items(rows, key = { it.text }) { row ->
                        Row(
                            Modifier.fillMaxWidth().selectable(
                                selected = selection == row,
                                role = Role.RadioButton,
                                onClick = { selection = row },
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selection == row, onClick = null)
                            Text(row.text, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = ::close) { Text("Cancelar") } },
        confirmButton = {
            TextButton(enabled = enabled && selection != null, onClick = {
                if (enabled) selection?.let { onApplyDraft(it.magnet); close() }
            }) { Text("Usar no campo Magnet") }
        },
    )
    return action
}
