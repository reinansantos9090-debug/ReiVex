package com.reivex.browser.offline

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FileUpload
import com.reivex.browser.ui.components.VexAlertDialog
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
    var question by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var requestedCollection by rememberSaveable { mutableStateOf<String?>(null) }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val collection = requestedCollection
        requestedCollection = null
        if (uri == null || busy) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            try {
                exportOfflinePackage(context, store, collection, uri)
                message = "Pacote offline exportado."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "Não foi possível exportar o pacote. O arquivo de destino pode estar incompleto."
            } finally {
                busy = false
            }
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || busy) return@rememberLauncherForActivityResult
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
        TextButton(enabled = !busy, onClick = { menu = true }) {
            Text(if (busy) "Processando pacote…" else "Transferir coleções")
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(if (activeCollection == null) "Exportar toda a biblioteca" else "Exportar esta coleção") },
                enabled = hasPages, onClick = { menu = false; requestedCollection = activeCollection; question = "export" })
            DropdownMenuItem(text = { Text("Importar pacote") }, leadingIcon = { Icon(Icons.Rounded.FileUpload, contentDescription = null) }, onClick = { menu = false; question = "import" })
        }
    }
    message?.let { Text(it) }
    question?.let { action ->
        val exporting = action == "export"
        VexAlertDialog(
            onDismissRequest = { question = null },
            title = { Text(if (exporting) "Exportar cópias offline?" else "Importar cópias offline?") },
            text = { Text(if (exporting) {
                "O pacote pode conter conteúdo pessoal das páginas e suas notas. Os destaques dos artigos ficam neste dispositivo e não entram no pacote. Cookies e configurações do perfil também ficam de fora."
            } else {
                "Use um pacote de origem confiável. As páginas serão copiadas para este perfil. Cópias repetidas podem ser adicionadas, mas nenhuma página atual será substituída."
            }) },
            confirmButton = { TextButton(onClick = {
                question = null
                message = null
                if (exporting) export.launch("reivex-colecoes.zip") else import.launch(arrayOf("application/zip", "application/octet-stream"))
            }) { Text(if (exporting) "Escolher destino" else "Escolher arquivo") } },
            dismissButton = { TextButton(onClick = { question = null }) { Text("Cancelar") } },
        )
    }
}

private suspend fun exportOfflinePackage(context: Context, store: BrowserOfflineStore, collection: String?, uri: Uri) =
    withContext(Dispatchers.IO) {
        val temporary = offlineTransferDirectory(context, "export")
        try {
            val file = File(temporary, "library.zip")
            store.exportCollection(collection, file, temporary) { ensureActive() }
            ensureActive()
            val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output")
            stream.use { output ->
                file.inputStream().use { input ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        ensureActive()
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
