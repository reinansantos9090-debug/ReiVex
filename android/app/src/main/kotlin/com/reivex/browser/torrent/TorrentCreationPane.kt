package com.reivex.browser.torrent

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
    val sources: List<Uri>, val outputName: String, val magnet: String, val bytes: ByteArray,
)

@Composable
internal fun TorrentCreationPane() {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<TorrentCreationDocument?>(null) }
    var pendingMultiple by remember { mutableStateOf<List<TorrentCreationDocument>>(emptyList()) }
    var pendingTree by remember { mutableStateOf<TorrentCreationTree?>(null) }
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
    val chooseMultiple = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        picking = false
        if (uris.isNotEmpty() && work == null) {
            if (uris.size !in 2..TorrentCreateMetainfo.MAX_MULTI_FILES) {
                notice = "Escolha de 2 a 128 arquivos."
            } else {
                work = scope.launch {
                    try {
                        val documents = uris.map { readTorrentCreationDocument(resolver, it) }
                        documents.forEach { TorrentCreateMetainfo.portableLeaf(it.name) }
                        pendingMultiple = documents.sortedBy { it.name }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        notice = "Use arquivos não vazios com nomes válidos e tamanho conhecido."
                    } finally {
                        work = null
                    }
                }
            }
        }
    }
    val chooseTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        picking = false
        if (uri != null && work == null) {
            work = scope.launch {
                try {
                    pendingTree = readTorrentCreationTree(resolver, uri)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: TorrentTreeReadFailure) {
                    notice = failure.message
                } catch (_: Exception) {
                    notice = "Não foi possível usar esta pasta. Confira a permissão, os nomes e o provedor."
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
                exportTorrentCreation(resolver, destination, output.sources, output.bytes)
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

    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        VexSectionLabel("Criar torrent", "Gere um .torrent v1 e um magnet para arquivos próprios, sem semear.")
        TextButton(onClick = {
            notice = null
            picking = true
            runCatching { choose.launch(arrayOf("*/*")) }.onFailure {
                picking = false
                notice = "Não foi possível abrir o seletor de arquivos."
            }
        }, enabled = !picking && work == null && artifact == null && pending == null && pendingMultiple.isEmpty() && pendingTree == null) { Text("Escolher arquivo próprio") }
        TextButton(onClick = {
            notice = null
            picking = true
            runCatching { chooseMultiple.launch(arrayOf("*/*")) }.onFailure {
                picking = false
                notice = "Não foi possível abrir o seletor de arquivos."
            }
        }, enabled = !picking && work == null && artifact == null && pending == null && pendingMultiple.isEmpty() && pendingTree == null) {
            Text("Escolher vários arquivos próprios")
        }
        TextButton(onClick = {
            notice = null
            if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
                notice = "Escolher uma pasta exige Android 10 ou posterior. Você ainda pode escolher arquivos."
                return@TextButton
            }
            picking = true
            runCatching { chooseTree.launch(null) }.onFailure {
                picking = false
                notice = "Não foi possível abrir o seletor de pastas."
            }
        }, enabled = !picking && work == null && artifact == null && pending == null && pendingMultiple.isEmpty() && pendingTree == null) {
            Text("Escolher pasta de arquivos próprios")
        }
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
    if (pendingMultiple.isNotEmpty()) {
        val documents = pendingMultiple
        ConfirmMultipleTorrentCreation(documents, onDismiss = { pendingMultiple = emptyList() }, onConfirm = { name ->
            pendingMultiple = emptyList()
            work = scope.launch {
                try {
                    artifact = createMultiTorrentArtifact(resolver, documents, name)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IllegalArgumentException) {
                    notice = "Confira se os nomes dos arquivos são distintos e o tamanho é compatível."
                } catch (_: Exception) {
                    notice = "Não foi possível criar o torrent. Confira se os arquivos estão acessíveis e não foram alterados."
                } finally {
                    work = null
                }
            }
        })
    }
    pendingTree?.let { tree ->
        ConfirmTorrentCreationCollection(
            paths = tree.files.map { it.path.joinToString("/") },
            initialName = tree.rootName,
            keepsFolders = true,
            onDismiss = { pendingTree = null },
            onConfirm = { name ->
                pendingTree = null
                work = scope.launch {
                    try {
                        artifact = createTreeTorrentArtifact(resolver, tree, name)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: IllegalArgumentException) {
                        notice = "Confira se os caminhos são distintos e o tamanho total é compatível."
                    } catch (_: Exception) {
                        notice = "Não foi possível criar o torrent. Confira se a pasta continua acessível e não foi alterada."
                    } finally {
                        work = null
                    }
                }
            },
        )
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
    TorrentCreationArtifact(listOf(document.uri), fileName, created.magnetUri, output.toByteArray())
}

private suspend fun createMultiTorrentArtifact(
    resolver: ContentResolver,
    documents: List<TorrentCreationDocument>,
    name: String,
): TorrentCreationArtifact = withContext(Dispatchers.IO) {
    val sources = documents.map { it.uri }
    require(sources.distinct().size == sources.size)
    val output = ByteArrayOutputStream()
    val coroutine = currentCoroutineContext()
    val selected = documents.map { document ->
        TorrentCreateMetainfo.MultiInput(document.name, document.size) {
            resolver.openInputStream(document.uri) ?: throw IOException("Selected file is unavailable")
        }
    }
    val created = TorrentCreateMetainfo.createMultiple(selected, name, output) { !coroutine.isActive }
    val outputName = (name + ".torrent").takeIf { it.toByteArray(Charsets.UTF_8).size <= 255 }
        ?: "Arquivos ReiVex.torrent"
    TorrentCreationArtifact(sources, outputName, created.magnetUri, output.toByteArray())
}

private suspend fun createTreeTorrentArtifact(
    resolver: ContentResolver, tree: TorrentCreationTree, name: String,
): TorrentCreationArtifact = withContext(Dispatchers.IO) {
    val output = ByteArrayOutputStream()
    val coroutine = currentCoroutineContext()
    val selected = tree.files.map { entry ->
        TorrentCreateMetainfo.TreeInput(entry.path, entry.size) {
            resolver.openInputStream(entry.uri) ?: throw IOException("Selected file is unavailable")
        }
    }
    val created = TorrentCreateMetainfo.createTree(selected, name, output) { !coroutine.isActive }
    val outputName = (name + ".torrent").takeIf { it.toByteArray(Charsets.UTF_8).size <= 255 }
        ?: "Arquivos ReiVex.torrent"
    TorrentCreationArtifact(tree.files.map { it.uri }, outputName, created.magnetUri, output.toByteArray())
}
