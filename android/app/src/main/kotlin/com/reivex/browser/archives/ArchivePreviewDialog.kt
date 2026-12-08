package com.reivex.browser.archives

import androidx.compose.foundation.background
import com.reivex.browser.ui.components.VexAlertDialog
import android.os.Build
import android.os.ParcelFileDescriptor
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reivex.browser.downloads.DownloadItem
import com.reivex.browser.downloads.completedFileUri
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal fun canPreviewArchive(item: DownloadItem): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isPreviewableArchive(item.name, item.mime)

private sealed interface PreviewState {
    data object Loading : PreviewState
    data class Ready(val rows: List<ArchivePreviewRow>) : PreviewState
    data class Unavailable(val message: String) : PreviewState
}

@Composable
internal fun ArchivePreviewDialog(item: DownloadItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state by produceState<PreviewState>(PreviewState.Loading, item.id, item.output) {
        value = withContext(Dispatchers.IO) {
            val io = currentCoroutineContext()
            try {
                val uri = completedFileUri(context, item) ?: throw java.io.FileNotFoundException()
                val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw java.io.FileNotFoundException()
                val rows = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use {
                    ArchiveIndex.read(it.channel) { io.ensureActive() }
                }
                PreviewState.Ready(rows)
            } catch (e: CancellationException) {
                throw e
            } catch (_: ArchivePreviewLimit) {
                PreviewState.Unavailable("O índice excede o limite da prévia ou usa uma variante ZIP não aceita (como ZIP64 ou volumes separados).")
            } catch (_: Exception) {
                PreviewState.Unavailable("Não foi possível ler o índice ZIP. Confira se o arquivo está disponível, íntegro e salvo localmente.")
            }
        }
    }
    VexAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Conteúdo do arquivo") },
        text = {
            Column {
                Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                when (val current = state) {
                    PreviewState.Loading -> Text("Lendo o índice…", modifier = Modifier.padding(top = 12.dp))
                    is PreviewState.Unavailable -> Text(current.message, modifier = Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error)
                    is PreviewState.Ready -> {
                        val rows = current.rows
                        VexSectionLabel(
                            title = "Índice do ZIP",
                            subtitle = if (rows.isEmpty()) "Nenhum item no índice." else "${rows.size} itens · nada foi extraído",
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                        LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                            items(rows) { row ->
                                Column(Modifier.fillMaxWidth().padding(vertical = 3.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium).padding(10.dp)) {
                                    Text(row.name, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    val kind = if (row.directory) "Pasta" else Formatter.formatFileSize(context, row.size)
                                    Text(kind + if (row.encrypted) " · Criptografado" else "",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}
