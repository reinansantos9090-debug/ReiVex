package com.reivex.browser.torrent

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexSectionLabel
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class TorrentCreationArtifact(
    val source: Uri, val outputName: String, val magnet: String, val bytes: ByteArray,
)

@Composable
internal fun TorrentCreationPane() {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<TorrentCreationDocument?>(null) }
    var artifact by remember { mutableStateOf<TorrentCreationArtifact?>(null) }
    var work by remember { mutableStateOf<Job?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }

    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { input ->
        picking = false
        if (input != null && work == null) {
            work = scope.launch {
                try {
                    val document = readTorrentCreationDocument(resolver, input)
                    if (document.size > TorrentCreateMetainfo.MAX_FILE_SIZE_BYTES) {
                        notice = "O arquivo passa do tamanho aceito para criar um torrent."
                    } else {
                        TorrentCreateMetainfo.sanitizeFilename(document.name)
                        pending = document
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    notice = "Não foi possível ler o nome e o tamanho deste arquivo."
                } finally {
                    work = null
                }
            }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-bittorrent")) { destination ->
        val output = artifact
        if (destination == null || output == null) {
            exporting = false
        } else scope.launch {
            try {
                exportTorrentCreation(resolver, destination, output.source, output.bytes)
                notice = "Arquivo .torrent salvo no local escolhido."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Do not delete a provider's document automatically after an incomplete write.
                notice = "Não foi possível salvar o .torrent. Confira o local escolhido antes de tentar de novo."
            } finally {
                exporting = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
        VexSectionLabel("Criar torrent", "Gere um .torrent v1 e um magnet para um arquivo, sem semear.")
        TextButton(onClick = {
            notice = null
            picking = true
            runCatching { choose.launch(arrayOf("*/*")) }.onFailure {
                picking = false
                notice = "Não foi possível abrir o seletor de arquivos."
            }
        }, enabled = !picking && work == null && artifact == null) { Text("Escolher arquivo próprio") }
        if (work != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { work?.cancel() }) { Text("Cancelar criação") }
        }
        if (artifact == null) notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    pending?.let { document ->
        ConfirmTorrentCreation(document, onDismiss = { pending = null }, onConfirm = {
            pending = null
            work = scope.launch {
                try {
                    artifact = createTorrentArtifact(resolver, document)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    notice = "Não foi possível criar o torrent. Confira se o arquivo está acessível e não foi alterado."
                } finally {
                    work = null
                }
            }
        })
    }
    artifact?.let { output ->
        TorrentCreationResult(output.outputName, exporting, notice,
            onExport = {
                notice = null
                exporting = true
                runCatching { export.launch(output.outputName) }.onFailure {
                    exporting = false
                    notice = "Não foi possível abrir o local de salvamento."
                }
            },
            onShareMagnet = {
                val payload = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, output.magnet)
                runCatching { context.startActivity(Intent.createChooser(payload, "Compartilhar link magnet")) }
                    .onFailure { notice = "Não foi possível abrir o menu de compartilhar." }
            },
            onDismiss = { artifact = null },
        )
    }
}

private suspend fun createTorrentArtifact(
    resolver: ContentResolver,
    document: TorrentCreationDocument,
): TorrentCreationArtifact = withContext(Dispatchers.IO) {
    val source = resolver.openInputStream(document.uri) ?: throw IOException("Selected file is unavailable")
    val output = ByteArrayOutputStream()
    val coroutine = currentCoroutineContext()
    val created = source.use {
        TorrentCreateMetainfo.create(it, document.size, document.name, output) { !coroutine.isActive }
    }
    val fileName = TorrentCreateMetainfo.sanitizeFilename(document.name) + ".torrent"
    TorrentCreationArtifact(document.uri, fileName, created.magnetUri, output.toByteArray())
}
