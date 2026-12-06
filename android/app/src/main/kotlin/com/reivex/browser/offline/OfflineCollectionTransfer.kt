package com.reivex.browser.offline

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
internal fun OfflineCollectionTransfer(
    store: BrowserOfflineStore,
    activeCollection: String?,
    hasPages: Boolean,
    onImported: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var question by remember(store.exportOwner) { mutableStateOf<String?>(null) }
    var chosenCollection by remember(store.exportOwner) { mutableStateOf<String?>(null) }
    var includeHighlights by remember(store.exportOwner) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var requestedCollection by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedOwner by rememberSaveable { mutableStateOf<String?>(null) }
    var requestedHighlights by rememberSaveable { mutableStateOf(false) }
    var requestedImportOwner by rememberSaveable { mutableStateOf<String?>(null) }

    val pickerPending = requestedOwner != null || requestedImportOwner != null
    val canTransfer = !busy && !pickerPending

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val collection = requestedCollection
        val owner = requestedOwner
        val highlights = requestedHighlights
        requestedCollection = null
        requestedOwner = null
        requestedHighlights = false
        if (uri == null || busy || owner != store.exportOwner) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                exportOfflinePackage(context, store, collection, highlights, uri)
                message = "Pacote offline exportado."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OfflineManifestTooLarge) {
                message = "O pacote tem muitos detalhes. Exporte uma coleção menor ou desmarque os destaques."
            } catch (_: Exception) {
                message = "Não foi possível exportar o pacote. O arquivo de destino pode estar incompleto."
            } finally {
                busy = false
            }
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val owner = requestedImportOwner
        requestedImportOwner = null
        if (uri == null || busy || owner != store.exportOwner) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                val count = importOfflinePackage(context, store, uri)
                message = "Páginas importadas: $count."
                onImported()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OfflineLimitException) {
                message = "Não há espaço no limite offline para importar este pacote."
            } catch (_: Exception) {
                message = "Não foi possível importar. Verifique se o pacote é do ReiVex e está completo."
            } finally {
                busy = false
            }
        }
    }
    Box {
        TextButton(enabled = canTransfer, onClick = { menu = true }) {
            Text(when {
                busy -> "Processando pacote…"
                pickerPending -> "Aguardando seletor…"
                else -> "Transferir coleções"
            })
        }
        DropdownMenu(expanded = menu && canTransfer, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(if (activeCollection == null) "Exportar toda a biblioteca" else "Exportar esta coleção") },
                enabled = canTransfer && hasPages, onClick = {
                    menu = false
                    chosenCollection = activeCollection
                    includeHighlights = false
                    question = "export"
                })
            DropdownMenuItem(text = { Text("Importar pacote") }, enabled = canTransfer, onClick = { menu = false; question = "import" })
        }
    }
    message?.let { Text(it) }
    question?.let { action ->
        val exporting = action == "export"
        AlertDialog(
            onDismissRequest = { question = null },
            title = { Text(if (exporting) "Exportar cópias offline?" else "Importar cópias offline?") },
            text = {
                if (exporting) Column {
                    Text("O ZIP não é criptografado e pode conter conteúdo pessoal das páginas e anotações. Não inclui o armazenamento de cookies nem as configurações do perfil.")
                    Row(
                        Modifier.toggleable(includeHighlights, role = Role.Checkbox) { includeHighlights = it },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(includeHighlights, onCheckedChange = null)
                        Text("Incluir destaques de artigos")
                    }
                } else Text("Use um pacote de origem confiável. As páginas serão copiadas para este perfil. Cópias repetidas podem ser adicionadas, mas nenhuma página atual será substituída.")
            },
            confirmButton = { TextButton(enabled = canTransfer, onClick = {
                question = null
                message = null
                if (exporting) {
                    requestedCollection = chosenCollection
                    requestedOwner = store.exportOwner
                    requestedHighlights = includeHighlights
                    export.launch("reivex-colecoes.zip")
                } else {
                    requestedImportOwner = store.exportOwner
                    import.launch(arrayOf("application/zip", "application/octet-stream"))
                }
            }) { Text(if (exporting) "Escolher destino" else "Escolher arquivo") } },
            dismissButton = { TextButton(onClick = { question = null }) { Text("Cancelar") } },
        )
    }
}

private suspend fun exportOfflinePackage(
    context: Context, store: BrowserOfflineStore, collection: String?, includeHighlights: Boolean, uri: Uri,
) =
    withContext(Dispatchers.IO) {
        val temporary = offlineTransferDirectory(context, "export")
        try {
            val file = File(temporary, "library.zip")
            store.exportCollection(collection, file, temporary, includeHighlights) { ensureActive() }
            ensureActive()
            val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output")
            stream.use { output ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
        } finally {
            temporary.deleteRecursively()
        }
    }

private suspend fun importOfflinePackage(context: Context, store: BrowserOfflineStore, uri: Uri): Int =
    withContext(Dispatchers.IO) {
        val temporary = offlineTransferDirectory(context, "import")
        try {
            val file = File(temporary, "library.zip")
            val payloads = File(temporary, "decoded")
            if (!payloads.mkdir()) throw IOException("No staging directory")
            val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("No input")
            stream.use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > OfflinePackageCodec.MAX_PACKAGE_BYTES) throw IOException("Package too large")
                        output.write(buffer, 0, count)
                    }
                }
            }
            val data = OfflinePackageCodec.decode(file, payloads) { ensureActive() }
            ensureActive()
            store.importPages(data) { ensureActive() }
        } finally {
            temporary.deleteRecursively()
        }
    }

private fun offlineTransferDirectory(context: Context, purpose: String): File =
    File(context.cacheDir, "offline-$purpose-${UUID.randomUUID()}").also {
        if (!it.mkdir()) throw IOException("No staging directory")
    }
