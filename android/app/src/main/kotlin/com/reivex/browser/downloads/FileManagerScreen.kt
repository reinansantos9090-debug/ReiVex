package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import android.net.Uri
import android.content.ComponentName
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.medialibrary.video.ExternalVideoActivity
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

private data class FileManagerEntryTarget(val entry: SafFileEntry, val parentDirectory: Uri)

/**
 * SAF file manager surface. The host owns the document-tree picker and must persist only the
 * read/write grant returned by that picker. Passing null renders the explicit folder chooser.
 */
@Composable
fun FileManagerScreen(
    treeUri: Uri?,
    catalog: FileManagerDownloadCatalog,
    onChooseFolder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repositoryResult = remember(context, treeUri, catalog) {
        treeUri?.let { runCatching { AndroidSafFileManagerRepository(context, it, catalog) } }
    }
    val repository = repositoryResult?.getOrNull()
    val repositoryError = repositoryResult?.exceptionOrNull()?.message
    var navigation by rememberSaveable(treeUri?.toString()) {
        mutableStateOf(treeUri?.let { listOf(it.toString()) }.orEmpty())
    }
    val directory = navigation.lastOrNull()
    var entries by remember { mutableStateOf<List<SafFileEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadedDirectory by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableStateOf(0) }
    var openingUri by remember { mutableStateOf<String?>(null) }
    var renameTarget by remember { mutableStateOf<FileManagerEntryTarget?>(null) }
    var deleteTarget by remember { mutableStateOf<FileManagerEntryTarget?>(null) }
    var renameText by rememberSaveable(renameTarget?.entry?.uri?.toString()) { mutableStateOf(renameTarget?.entry?.name.orEmpty()) }

    var selecting by remember(directory) { mutableStateOf(false) }
    var selectedUris by remember(directory) { mutableStateOf<Set<Uri>>(emptySet()) }
    var batchDialog by remember(directory) { mutableStateOf(false) }
    var batchPrefix by rememberSaveable { mutableStateOf("Arquivo_") }
    var batchNumber by rememberSaveable { mutableStateOf("1") }
    var batchRunning by remember { mutableStateOf(false) }
    var singleMutationRunning by remember { mutableStateOf(false) }
    var batchResult by remember { mutableStateOf<String?>(null) }
    val cancelBatch = remember { AtomicBoolean(false) }

    DisposableEffect(repository, cancelBatch) {
        onDispose { cancelBatch.set(true) }
    }

    fun openWithAnotherApp(entry: SafFileEntry) {
        val target = Intent.createChooser(
            fileManagerExternalViewIntent(entry.uri, entry.name, entry.mimeType),
            "Abrir com outro aplicativo",
        ).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, ExternalVideoActivity::class.java)))
        try {
            context.startActivity(target)
        } catch (_: Exception) {
            Toast.makeText(context, "Não foi possível abrir este arquivo em outro aplicativo.", Toast.LENGTH_SHORT).show()
        }
    }

    fun openFile(entry: SafFileEntry, externalOnly: Boolean = false) {
        val activeRepository = repository ?: return
        if (openingUri != null) return
        val parentDirectory = directory?.let(Uri::parse) ?: return
        openingUri = entry.uri.toString()
        scope.launch {
            try {
                val verified = withContext(Dispatchers.IO) {
                    activeRepository.resolveFileForOpen(entry.uri, parentDirectory)
                }
                if (navigation.lastOrNull() != parentDirectory.toString()) return@launch
                if (externalOnly) {
                    openWithAnotherApp(verified)
                } else when (val route = fileManagerOpenRoute(verified.mimeType, verified.name)) {
                    is FileManagerOpenRoute.Internal -> {
                        context.startActivity(
                            FileManagerPreviewActivity.createIntent(context, verified.uri, route.category),
                        )
                    }
                    FileManagerOpenRoute.External -> openWithAnotherApp(verified)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "Não foi possível abrir este arquivo."
            } finally {
                openingUri = null
            }
        }
    }

    LaunchedEffect(repository, directory, revision) {
        val activeRepository = repository ?: return@LaunchedEffect
        val directoryUri = directory?.let { Uri.parse(it) } ?: return@LaunchedEffect
        loading = true
        error = null
        try {
            entries = withContext(Dispatchers.IO) { activeRepository.list(directoryUri) }
            loadedDirectory = directory
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = when (failure) {
                is SecurityException -> "A permissão dessa pasta foi removida. Escolha a pasta novamente."
                else -> failure.message ?: "Não foi possível acessar esta pasta."
            }
            entries = emptyList()
            loadedDirectory = directory
        } finally {
            loading = false
        }
    }
    BackHandler(enabled = batchRunning || singleMutationRunning || selecting || navigation.size > 1) {
        when {
            batchRunning -> cancelBatch.set(true)
            singleMutationRunning -> Unit
            selecting -> { selecting = false; selectedUris = emptySet() }
            else -> navigation = navigation.dropLast(1)
        }
    }

    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (treeUri != null && navigation.size > 1) {
                IconButton(enabled = !batchRunning && !singleMutationRunning && !selecting, onClick = { navigation = navigation.dropLast(1) }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar à pasta anterior")
                }
            }
            Column(Modifier.weight(1f)) {
                Text("Gerenciador de arquivos", style = MaterialTheme.typography.titleLarge)
                Text(if (navigation.size <= 1) "Pasta escolhida" else "Subpasta · nível ${navigation.size - 1}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(enabled = !batchRunning && !singleMutationRunning && !selecting, onClick = onChooseFolder) { Text("Escolher pasta") }
        }
        if (treeUri == null) {
            Text("Escolha uma pasta para ver e organizar os arquivos autorizados.")
            TextButton(onClick = onChooseFolder) { Text("Selecionar pasta") }
        } else if (repository == null) {
            Text(repositoryError ?: "A permissão desta pasta não está disponível. Escolha a pasta novamente.",
                color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onChooseFolder) { Text("Escolher pasta novamente") }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Pasta escolhida", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (navigation.size > 1) {
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${navigation.size - 1} nível(is) abaixo", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val ready = !loading && loadedDirectory == directory && !batchRunning && !singleMutationRunning
            batchResult?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (batchRunning) {
                CircularProgressIndicator()
                Text("Renomeando arquivos. A interrupção é aplicada após a operação atual.")
                TextButton(onClick = { cancelBatch.set(true) }) { Text("Interromper") }
            } else if (selecting) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${selectedUris.size}/$FILE_BATCH_RENAME_LIMIT selecionado(s)", Modifier.weight(1f))
                    TextButton(enabled = ready && selectedUris.isNotEmpty(), onClick = { batchDialog = true }) { Text("Renomear") }
                    TextButton(onClick = { selecting = false; selectedUris = emptySet() }) { Text("Cancelar") }
                }
            } else {
                TextButton(enabled = ready && entries.any { !it.isDirectory }, onClick = {
                    selecting = true
                    selectedUris = emptySet()
                    batchResult = null
                }) { Text("Renomear em lote") }
            }
            if (!ready && entries.isEmpty()) CircularProgressIndicator()
            if (ready && error == null && entries.isEmpty()) Text("Esta pasta está vazia.")
            if (ready && entries.isNotEmpty()) {
                VexSectionLabel("Conteúdo da pasta", "${entries.size} item(ns)")
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(entries, key = { it.uri.toString() }) { entry ->
                    var menuOpen by remember(entry.uri) { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (selecting && !entry.isDirectory) Checkbox(
                            checked = entry.uri in selectedUris,
                            enabled = ready && (entry.uri in selectedUris || selectedUris.size < FILE_BATCH_RENAME_LIMIT),
                            onCheckedChange = { checked ->
                                selectedUris = if (checked) selectedUris + entry.uri else selectedUris - entry.uri
                            },
                        )
                        Icon(if (entry.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Description,
                            contentDescription = null, modifier = Modifier.size(24.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f)
                            .clickable(enabled = ready && openingUri != entry.uri.toString() && (!selecting || !entry.isDirectory)) {
                                if (selecting) {
                                    if (entry.uri in selectedUris) selectedUris = selectedUris - entry.uri
                                    else if (selectedUris.size < FILE_BATCH_RENAME_LIMIT) selectedUris = selectedUris + entry.uri
                                } else if (entry.isDirectory) {
                                    loading = true
                                    navigation = navigation + entry.uri.toString()
                                } else openFile(entry)
                            }.padding(12.dp)) {
                            Text(entry.name, style = MaterialTheme.typography.titleSmall)
                            Text(if (entry.isDirectory) "Pasta" else entry.size?.let { formatFileManagerSize(it) } ?: "Tamanho desconhecido",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        BoxMenu(
                            expanded = menuOpen,
                            onExpand = { menuOpen = true },
                            onDismiss = { menuOpen = false },
                            onOpenWithAnotherApp = {
                                menuOpen = false
                                if (ready) openFile(entry, externalOnly = true)
                            },
                            onRename = {
                                menuOpen = false
                                renameTarget = FileManagerEntryTarget(entry, Uri.parse(directory ?: requireNotNull(treeUri).toString()))
                                renameText = entry.name
                            },
                            onDelete = {
                                menuOpen = false
                                deleteTarget = FileManagerEntryTarget(entry, Uri.parse(directory ?: requireNotNull(treeUri).toString()))
                            },
                            enabled = ready && !selecting && !entry.isDirectory,
                        )
                    }
                }
            }
        }
    }

    if (batchDialog) {
        val selected = remember(entries, selectedUris) { entries.filter { it.uri in selectedUris } }
        val preview = remember(selected, entries, batchPrefix, batchNumber) {
            runCatching { planFileBatchRename(selected, entries, batchPrefix, batchNumber.toIntOrNull() ?: 0) }
        }
        VexAlertDialog(
            onDismissRequest = { batchDialog = false },
            title = { Text("Renomear ${selected.size} arquivo(s)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = batchPrefix, onValueChange = { batchPrefix = it.take(220) },
                        label = { Text("Prefixo") }, singleLine = true)
                    OutlinedTextField(value = batchNumber, onValueChange = { batchNumber = it.take(10) },
                        label = { Text("Primeiro número") }, singleLine = true)
                    Text("As extensões serão preservadas. Os nomes já alterados não são desfeitos ao interromper.",
                        style = MaterialTheme.typography.bodySmall)
                    preview.exceptionOrNull()?.let { Text(it.message.orEmpty(), color = MaterialTheme.colorScheme.error) }
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                        items(preview.getOrNull().orEmpty(), key = { it.source.uri.toString() }) { item ->
                            Text("${item.source.name} → ${item.newName}", Modifier.padding(vertical = 4.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = preview.isSuccess && !batchRunning, onClick = {
                    val repo = repository ?: return@TextButton
                    val parent = directory?.let(Uri::parse) ?: return@TextButton
                    val plan = preview.getOrNull() ?: return@TextButton
                    batchDialog = false
                    batchRunning = true
                    cancelBatch.set(false)
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                executeFileBatchRename(repo, parent, plan, cancelBatch::get)
                            }
                            batchResult = result.message()
                        } finally {
                            batchRunning = false
                            selecting = false
                            selectedUris = emptySet()
                            revision++
                        }
                    }
                }) { Text("Confirmar renomeação") }
            },
            dismissButton = { TextButton(onClick = { batchDialog = false }) { Text("Voltar") } },
        )
    }

    renameTarget?.let { target ->
        VexAlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Renomear arquivo") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = renameText, onValueChange = { renameText = it.take(240) },
                        label = { Text("Novo nome") }, singleLine = true)
                    Text("O provedor pode atualizar o endereço do arquivo. O ReiVex salvará a nova referência.",
                        style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(enabled = renameText.trim().isNotEmpty(), onClick = {
                    val repo = repository ?: return@TextButton
                    val oldTarget = target.entry
                    val parentDirectory = target.parentDirectory
                    val newName = renameText
                    renameTarget = null
                    singleMutationRunning = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { repo.rename(oldTarget.uri, parentDirectory, newName) }
                            revision++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: FileManagerCatalogUpdateException) {
                            error = "O arquivo mudou de nome, mas a referência salva não foi atualizada. URI: ${failure.renamedUri}"
                            revision++
                        } catch (failure: FileManagerProviderUriException) {
                            error = "O provedor renomeou o arquivo, mas retornou uma referência que o ReiVex não pode usar. URI: ${failure.providerUri}"
                            revision++
                        } catch (failure: Exception) {
                            error = failure.message ?: "Não foi possível renomear o arquivo."
                        } finally {
                            singleMutationRunning = false
                        }
                    }
                }) { Text("Renomear") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancelar") } },
        )
    }
    deleteTarget?.let { target ->
        VexAlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Apagar arquivo fisicamente?") },
            text = { Text("${target.entry.name} será apagado da pasta. O registro de download, se houver, permanecerá no histórico. Essa ação não pode ser desfeita.") },
            confirmButton = {
                TextButton(onClick = {
                    val repo = repository ?: return@TextButton
                    deleteTarget = null
                    singleMutationRunning = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { repo.delete(target.entry.uri, target.parentDirectory) }
                            revision++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = failure.message ?: "Não foi possível apagar o arquivo."
                        } finally {
                            singleMutationRunning = false
                        }
                    }
                }) { Text("Apagar arquivo") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun BoxMenu(
    expanded: Boolean,
    onExpand: () -> Unit,
    onDismiss: () -> Unit,
    onOpenWithAnotherApp: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    enabled: Boolean,
) {
    androidx.compose.foundation.layout.Box {
        IconButton(onClick = onExpand, enabled = enabled) { Icon(Icons.Rounded.MoreVert, "Ações do arquivo") }
        DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
            DropdownMenuItem(text = { Text("Abrir com outro aplicativo") }, leadingIcon = { Icon(Icons.Rounded.OpenInNew, contentDescription = null) }, onClick = onOpenWithAnotherApp)
            DropdownMenuItem(text = { Text("Renomear") }, leadingIcon = { Icon(Icons.Rounded.DriveFileRenameOutline, contentDescription = null) }, onClick = onRename)
            DropdownMenuItem(text = { Text("Apagar arquivo") }, leadingIcon = { Icon(Icons.Rounded.Delete, null) }, onClick = onDelete)
        }
    }
}

private fun formatFileManagerSize(bytes: Long): String = when {
    bytes < 1_000L -> "$bytes B"
    bytes < 1_000_000L -> "%.1f KB".format(bytes / 1_000.0)
    bytes < 1_000_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
    else -> "%.1f GB".format(bytes / 1_000_000_000.0)
}
