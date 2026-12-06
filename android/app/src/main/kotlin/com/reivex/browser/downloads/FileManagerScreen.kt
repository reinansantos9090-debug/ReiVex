package com.reivex.browser.downloads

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.AlertDialog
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
    val batchCurrent = remember(repository, directory, revision) { AtomicBoolean(true) }
    DisposableEffect(batchCurrent) { onDispose { batchCurrent.set(false) } }
    var batchSelecting by remember(batchCurrent) { mutableStateOf(false) }
    var batchSelected by remember(batchCurrent) { mutableStateOf<Set<Uri>>(emptySet()) }
    var batchRuleOpen by remember(batchCurrent) { mutableStateOf(false) }
    var batchPlan by remember(batchCurrent) { mutableStateOf<SafBatchRenamePlan?>(null) }
    var batchResult by remember(repository, directory) { mutableStateOf<String?>(null) }
    var batchBusy by remember { mutableStateOf(false) }
    var singleMutation by remember { mutableStateOf(false) }

    fun prepareBatch(operation: DownloadRenameRule.Operation) {
        val repo = repository ?: return
        val parent = directory?.let(Uri::parse) ?: return
        if (batchBusy || batchSelected.isEmpty()) return
        val selected = entries.filter { it.uri in batchSelected }
        if (selected.size != batchSelected.size) return
        batchRuleOpen = false
        batchBusy = true
        batchResult = null
        scope.launch {
            try {
                val plan = withContext(Dispatchers.IO) { repo.previewBatchRename(parent, selected, operation) }
                if (batchCurrent.get()) batchPlan = plan
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (batchCurrent.get()) batchResult = "Não foi possível revisar a seleção. Atualize a pasta e tente novamente."
            } finally {
                batchBusy = false
            }
        }
    }

    fun applyBatch(plan: SafBatchRenamePlan) {
        val repo = repository ?: return
        if (batchBusy || !batchCurrent.get() || plan.repository !== repo || plan.directory.toString() != directory) return
        batchPlan = null
        batchBusy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { repo.applyBatchRename(plan, batchCurrent::get) }
                if (batchCurrent.get()) {
                    batchResult = buildString {
                        append("${result.completed} renomeados")
                        if (result.remaining > 0) append(" · ${result.remaining} não executados")
                        append(".")
                        result.problem?.let { append(" "); append(it) }
                    }
                    revision++
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (batchCurrent.get()) {
                    batchResult = "Não foi possível confirmar o lote. Confira o estado atual da pasta."
                    revision++
                }
            } finally {
                batchBusy = false
            }
        }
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
    BackHandler(enabled = navigation.size > 1 || batchSelecting || batchBusy) {
        if (!batchBusy) {
            if (batchSelecting) { batchSelecting = false; batchSelected = emptySet() }
            else navigation = navigation.dropLast(1)
        }
    }

    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (treeUri != null && navigation.size > 1) {
                IconButton(enabled = !batchBusy, onClick = { navigation = navigation.dropLast(1) }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar à pasta anterior")
                }
            }
            Column(Modifier.weight(1f)) {
                Text("Gerenciador de arquivos", style = MaterialTheme.typography.titleLarge)
                Text("Arquivos da pasta escolhida", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(enabled = !batchBusy, onClick = onChooseFolder) { Text("Escolher pasta") }
        }
        if (treeUri == null) {
            Text("Escolha uma pasta para ver e organizar os arquivos autorizados.")
            TextButton(onClick = onChooseFolder) { Text("Selecionar pasta") }
        } else if (repository == null) {
            Text(repositoryError ?: "A permissão desta pasta não está disponível. Escolha a pasta novamente.",
                color = MaterialTheme.colorScheme.error)
            TextButton(onClick = onChooseFolder) { Text("Escolher pasta novamente") }
        } else {
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val ready = !loading && loadedDirectory == directory
            val browseEnabled = ready && !batchBusy && !singleMutation
            batchResult?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (batchBusy) Text("Processando renomeação…", style = MaterialTheme.typography.bodyMedium)
            if (catalog is SafBatchRenameCatalog && entries.any { !it.isDirectory && it.canBatchRename }) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (!batchSelecting) {
                        TextButton(enabled = browseEnabled && openingUri == null,
                            onClick = { batchSelecting = true; batchResult = null }) { Text("Renomear em lote") }
                    } else {
                        Text("${batchSelected.size}/$SAF_BATCH_RENAME_LIMIT selecionados", Modifier.weight(1f))
                        TextButton(enabled = !batchBusy, onClick = { batchSelecting = false; batchSelected = emptySet() }) {
                            Text("Sair da seleção")
                        }
                        TextButton(enabled = browseEnabled && batchSelected.isNotEmpty(), onClick = { batchRuleOpen = true }) {
                            Text("Revisar")
                        }
                    }
                }
            }
            if (!ready && entries.isEmpty()) CircularProgressIndicator()
            if (ready && error == null && entries.isEmpty()) Text("Esta pasta está vazia.")
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(entries, key = { it.uri.toString() }) { entry ->
                    var menuOpen by remember(entry.uri) { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (entry.isDirectory) Icons.Filled.Folder else Icons.Filled.Description,
                            contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        val selected = entry.uri in batchSelected
                        val selectable = batchSelecting && !entry.isDirectory && entry.canBatchRename &&
                            (selected || batchSelected.size < SAF_BATCH_RENAME_LIMIT)
                        fun toggleSelection() {
                            batchSelected = if (selected) batchSelected - entry.uri else batchSelected + entry.uri
                        }
                        if (batchSelecting && !entry.isDirectory && entry.canBatchRename) {
                            Checkbox(checked = selected, onCheckedChange = { toggleSelection() },
                                enabled = browseEnabled && selectable)
                        }
                        Column(Modifier.weight(1f)
                            .clickable(enabled = browseEnabled &&
                                (if (batchSelecting) selectable else openingUri != entry.uri.toString())) {
                                if (batchSelecting) toggleSelection()
                                else if (entry.isDirectory) {
                                    loading = true
                                    navigation = navigation + entry.uri.toString()
                                } else openFile(entry)
                            }.padding(horizontal = 12.dp, vertical = 10.dp)) {
                            Text(entry.name, style = MaterialTheme.typography.bodyLarge)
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
                            enabled = browseEnabled && !batchSelecting && !entry.isDirectory,
                        )
                    }
                }
            }
            Text("O registro do download permanece no histórico quando o arquivo físico é apagado.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (batchRuleOpen) SafBatchRenameRuleDialog(onDismiss = { batchRuleOpen = false }, onPreview = ::prepareBatch)
    batchPlan?.let { plan ->
        SafBatchRenameConfirmDialog(plan, onDismiss = { batchPlan = null }, onConfirm = { applyBatch(plan) })
    }

    renameTarget?.let { target ->
        AlertDialog(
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
                    singleMutation = true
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
                            singleMutation = false
                        }
                    }
                }) { Text("Renomear") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancelar") } },
        )
    }
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Apagar arquivo fisicamente?") },
            text = { Text("${target.entry.name} será apagado da pasta. O registro de download, se houver, permanecerá no histórico. Essa ação não pode ser desfeita.") },
            confirmButton = {
                TextButton(onClick = {
                    val repo = repository ?: return@TextButton
                    deleteTarget = null
                    singleMutation = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { repo.delete(target.entry.uri, target.parentDirectory) }
                            revision++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = failure.message ?: "Não foi possível apagar o arquivo."
                        } finally {
                            singleMutation = false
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
        IconButton(onClick = onExpand, enabled = enabled) { Icon(Icons.Filled.MoreVert, "Ações do arquivo") }
        DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
            DropdownMenuItem(text = { Text("Abrir com outro aplicativo") }, onClick = onOpenWithAnotherApp)
            DropdownMenuItem(text = { Text("Renomear") }, onClick = onRename)
            DropdownMenuItem(text = { Text("Apagar arquivo") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = onDelete)
        }
    }
}

private fun formatFileManagerSize(bytes: Long): String = when {
    bytes < 1_000L -> "$bytes B"
    bytes < 1_000_000L -> "%.1f KB".format(bytes / 1_000.0)
    bytes < 1_000_000_000L -> "%.1f MB".format(bytes / 1_000_000.0)
    else -> "%.1f GB".format(bytes / 1_000_000_000.0)
}
