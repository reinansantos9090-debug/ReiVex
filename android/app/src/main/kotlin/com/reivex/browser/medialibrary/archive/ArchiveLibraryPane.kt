package com.reivex.browser.medialibrary.archive

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.archives.ArchivePreviewRow
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ArchiveLibraryPane(selected: Uri?, files: List<Uri>, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var task by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var entries by remember(selected) { mutableStateOf<List<ArchivePreviewRow>>(emptyList()) }
    var ready by remember(selected) { mutableStateOf(false) }
    var loading by remember(selected) { mutableStateOf(false) }
    var name by remember(selected) { mutableStateOf("Arquivo") }
    var compressFiles by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var pendingFolderSource by remember { mutableStateOf<Uri?>(null) }
    var pendingGzipSource by remember { mutableStateOf<Uri?>(null) }
    var pendingTarSource by remember { mutableStateOf<Uri?>(null) }
    var selectedEntries by remember(selected) { mutableStateOf<Set<String>>(emptySet()) }
    var pendingEntrySelection by remember { mutableStateOf<Pair<Uri, Set<String>>?>(null) }

    fun perform(work: suspend () -> String) {
        if (task?.isActive == true) return
        result = null
        task = scope.launch {
            try {
                result = work()
            } catch (c: CancellationException) {
                throw c
            } catch (e: GzipExtractionLimit) {
                result = e.message ?: "O arquivo excede os limites de extração."
            } catch (e: GzipExtractionTimeout) {
                result = e.message ?: "A extração excedeu o tempo limite."
            } catch (e: GzipPartialOutputFailure) {
                result = e.message ?: "A pasta incompleta não pôde ser removida. Confira o destino escolhido."
            } catch (e: TarExtractionFailure) {
                result = e.message ?: "Não foi possível concluir a extração TAR."
            } catch (e: FolderZipFailure) {
                result = e.message ?: "Não foi possível criar o ZIP da pasta."
            } catch (e: IllegalArgumentException) {
                result = e.message ?: "Não foi possível processar o arquivo."
            } catch (e: Exception) {
                result = "Não foi possível concluir. Confira o arquivo, o espaço e a pasta escolhida."
            } finally {
                task = null
            }
        }
    }

    val extractDestination = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null && selected != null && ready) perform {
            val count = SafeZipOperations.extract(context, selected, tree)
            "Extração concluída. ${if (count == 1) "1 item" else "$count itens"} em uma nova pasta ReiVex ZIP."
        }
    }
    val extractSelectedDestination = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val chosen = pendingEntrySelection
        pendingEntrySelection = null
        if (tree != null && chosen != null && ready && selected == chosen.first && chosen.first in files) perform {
            val count = SafeZipOperations.extractSelected(context, chosen.first, tree, chosen.second)
            "Extração concluída. ${if (count == 1) "1 arquivo" else "$count arquivos"} em uma nova pasta ReiVex ZIP."
        }
    }
    val compressDestination = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null && compressFiles.isNotEmpty()) {
            val picked = compressFiles
            perform { "Arquivo criado: ${SafeZipOperations.compress(context, picked, tree)}" }
        }
    }
    val folderDestination = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val source = pendingFolderSource
        pendingFolderSource = null
        if (tree != null && source != null) perform {
            val output = SafeZipFolderOperations.compress(context, source, tree)
            "ZIP criado: $output. A estrutura e as pastas vazias foram mantidas; arquivos ocultos listados pelo provedor também foram incluídos."
        }
    }
    val folderSource = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        pendingFolderSource = tree
        if (tree != null) folderDestination.launch(null)
    }
    val gzipDestination = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val source = pendingGzipSource
        pendingGzipSource = null
        if (tree != null && source != null && source == selected && source.let { it in files }) perform {
            try {
                val output = SafeGzipOperations.extract(context, source, tree)
                "GZIP descomprimido: $output. O original foi mantido."
            } catch (_: java.util.zip.ZipException) {
                "O arquivo GZIP está inválido ou contém um CRC incorreto."
            } catch (_: java.io.EOFException) {
                "O arquivo GZIP terminou antes do esperado."
            }
        }
    }
    val tarDestination = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val source = pendingTarSource
        pendingTarSource = null
        if (tree != null && source != null && source == selected && source in files) perform {
            val count = SafeTarOperations.extract(context, source, tree)
            "Extração TAR concluída: $count itens em uma nova pasta. O original foi mantido."
        }
    }
    val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked ->
        compressFiles = picked.distinct()
        if (compressFiles.isNotEmpty()) compressDestination.launch(null)
    }
    LaunchedEffect(context, selected) {
        if (selected == null) return@LaunchedEffect
        name = withContext(Dispatchers.IO) { libraryFileName(context, selected) }
        if (!name.endsWith(".zip", true)) return@LaunchedEffect
        loading = true
        try {
            entries = SafeZipOperations.list(context, selected)
            ready = entries.isNotEmpty() && entries.none { it.encrypted }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            result = "Não foi possível ler o índice do ZIP."
        } finally {
            loading = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Outros arquivos", selected?.let { name }, onBack = onBack)
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (loading || task != null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            result?.let { message -> item { Text(message) } }
            if (task != null) item { TextButton(onClick = { task?.cancel() }) { Text("Cancelar operação") } }
            if (selected == null) item {
                VexSectionLabel("Compactar arquivos em ZIP", "O ReiVex cria um ZIP novo e mantém os originais.")
                OutlinedButton(enabled = task == null, onClick = { sourcePicker.launch(arrayOf("*/*")) }) {
                    Text("Selecionar arquivos")
                }
            }
            if (selected == null) item {
                VexSectionLabel("Compactar uma pasta", "Escolha a origem e um destino separado. A estrutura, as pastas vazias e os arquivos ocultos listados pelo provedor são preservados.")
                Text("Limites: 1.500 itens, 256 MB por arquivo, 1 GB total e prazo verificado de 2 minutos; o provedor SAF pode demorar mais para responder.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled = task == null, onClick = { folderSource.launch(null) }) {
                    Text("Selecionar pasta")
                }
            } else if (name.endsWith(".tar", true) && selected?.let { it in files } == true) {
                item {
                    VexSectionLabel("Extrair TAR", "Extrai arquivos TAR sem compactação em uma nova pasta dentro do destino escolhido.")
                    Text("Somente ustar padrão, arquivos e pastas comuns; extensões GNU/PAX não são aceitas. Limites: 1.500 itens, 256 MB por arquivo, 1 GB total e 2 minutos.",
                        style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled = task == null, onClick = {
                        selected?.let { source -> pendingTarSource = source; tarDestination.launch(null) }
                    }) { Text("Extrair .tar") }
                }
            } else if (name.endsWith(".gz", true) && selected?.let { it in files } == true) {
                item {
                    VexSectionLabel("Descomprimir GZIP", "Descomprime um único arquivo GZIP em uma nova pasta da pasta escolhida.")
                    Text("Limites: até 256 MB comprimidos, 1 GB descomprimido e 2 minutos.",
                        style = MaterialTheme.typography.bodySmall)
                    if (name.endsWith(".tar.gz", true)) {
                        Text("Será criado um arquivo .tar. Se quiser, selecione-o depois para abrir o conteúdo TAR separadamente.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(enabled = task == null, onClick = {
                        selected?.let { source ->
                            pendingGzipSource = source
                            gzipDestination.launch(null)
                        }
                    }) { Text("Descomprimir .gz") }
                }
            } else if (!name.endsWith(".zip", true)) item {
                VexEmptyState("Prévia indisponível", "Use “Abrir em outro app” na lista para tipos que o ReiVex não visualiza.")
            } else {
                if (ready && selected in files) item {
                    OutlinedButton(enabled = task == null, onClick = { extractDestination.launch(null) }) {
                        Text("Extrair todos")
                    }
                    Text("A extração usa uma nova pasta dentro do destino escolhido.")
                }
                if (selectedEntries.isNotEmpty() && ready && selected in files) item {
                    OutlinedButton(enabled = task == null, onClick = {
                        selected?.let { archive ->
                            pendingEntrySelection = archive to selectedEntries
                            extractSelectedDestination.launch(null)
                        }
                    }) {
                        Text("Extrair selecionados (${selectedEntries.size})")
                    }
                }
                if (!loading && entries.isEmpty() && result == null) item {
                    VexEmptyState("ZIP vazio", "Este arquivo não contém itens para extrair.")
                }
                if (entries.isNotEmpty()) item { VexSectionLabel("Conteúdo do ZIP") }
                items(entries) { entry ->
                    val checked = entry.rawName in selectedEntries
                    ListItem(
                        headlineContent = { Text(entry.name, style = MaterialTheme.typography.titleSmall) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        supportingContent = {
                            Text(when {
                                entry.encrypted -> "Protegido"
                                entry.directory -> "Pasta"
                                else -> "${entry.size} bytes"
                            })
                        },
                        leadingContent = if (entry.directory) null else ({
                            Checkbox(
                                checked = checked,
                                enabled = ready && task == null && selected in files,
                                onCheckedChange = { enabled ->
                                    selectedEntries = if (enabled) selectedEntries + entry.rawName
                                    else selectedEntries - entry.rawName
                                },
                            )
                        }),
                    )
                }
            }
        }
    }
}
