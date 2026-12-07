package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexTonalPanel
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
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
import androidx.documentfile.provider.DocumentFile
import com.reivex.browser.ui.components.VexSectionLabel
import com.reivex.browser.ui.components.VexScreenHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

@Composable
internal fun DownloadIntegritySfvScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    var manifest by remember { mutableStateOf<Uri?>(null) }
    var folder by remember { mutableStateOf<Uri?>(null) }
    var items by remember { mutableStateOf(emptyList<DownloadIntegritySfv.ItemResult>()) }
    var report by remember { mutableStateOf<DownloadIntegrityReport?>(null) }
    var progress by remember { mutableStateOf<DownloadIntegritySfv.Progress?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val reportExport = rememberIntegrityReportExport()

    val manifestPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            manifest = it.data?.data?.takeIf { uri -> uri.scheme == "content" }
            items = emptyList()
            report = null
            reportExport.clearMessage()
            message = if (manifest == null) "O seletor não retornou um arquivo." else ""
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            folder = it.data?.data?.takeIf { uri -> uri.scheme == "content" }
            items = emptyList()
            report = null
            reportExport.clearMessage()
            message = if (folder == null) "O seletor não retornou uma pasta." else ""
        }
    }
    val back: () -> Unit = { if (busy) job?.cancel() else if (!reportExport.busy) onBack() }
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader(title = "Lista SFV", subtitle = "Verifique vários arquivos locais por CRC32.", onBack = back)
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                VexTonalPanel(verticalSpacing = 8.dp) {
                    VexSectionLabel("Lista e pasta", DownloadIntegritySfvPresentation.NOTICE)
                    OutlinedButton(enabled = !busy && !reportExport.busy, onClick = {
                        try {
                            manifestPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "*/*"
                                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                            })
                        } catch (_: android.content.ActivityNotFoundException) {
                            message = "O seletor de arquivos do Android não está disponível."
                        }
                    }) { Text(if (manifest == null) "Escolher arquivo SFV" else "Trocar arquivo SFV") }
                    OutlinedButton(enabled = !busy && !reportExport.busy, onClick = {
                        try {
                            folderPicker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                            })
                        } catch (_: android.content.ActivityNotFoundException) {
                            message = "O seletor de pastas do Android não está disponível."
                        }
                    }) { Text(if (folder == null) "Escolher pasta dos arquivos" else "Trocar pasta dos arquivos") }
                    if (busy) {
                        val current = progress
                        if (current == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else {
                            LinearProgressIndicator(progress = { current.completed.toFloat() / current.total }, modifier = Modifier.fillMaxWidth())
                            Text("${current.completed} de ${current.total} verificados")
                        }
                    }
                    if (message.isNotEmpty()) Text(message)
                    if (items.isNotEmpty()) Text("${items.count { it.status == DownloadIntegritySfv.Status.MATCH }} de ${items.size} correspondem")
                    IntegrityReportExportControl(reportExport, report, manifest)
                }
            }
            items(items, key = { it.entry.path }) { item ->
                Column {
                    Text(item.entry.path, style = MaterialTheme.typography.titleSmall)
                    Text(DownloadIntegritySfvPresentation.status(item.status), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Button(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            enabled = !reportExport.busy && (busy || (manifest != null && folder != null)),
            onClick = {
                if (busy) job?.cancel()
                else if (!reportExport.busy) {
                    val selected = manifest ?: return@Button
                    val directory = folder ?: return@Button
                    busy = true
                    items = emptyList()
                    report = null
                    reportExport.clearMessage()
                    message = ""
                    job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            val name = runInterruptible(Dispatchers.IO) {
                                resolver.query(selected, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
                            }
                            if (name?.endsWith(".sfv", ignoreCase = true) != true) {
                                message = "Escolha um documento com extensão .sfv."
                                return@launch
                            }
                            val tree = DocumentFile.fromTreeUri(context, directory)
                            if (tree == null) {
                                message = "A pasta selecionada não está disponível."
                                return@launch
                            }
                            val result = DownloadIntegritySfv.verify(resolver, selected, tree) { progress = it }
                            report = withContext(Dispatchers.Default) { DownloadIntegrityReport.sfv(result) }
                            items = result.entries
                            message = result.error?.let(DownloadIntegritySfvPresentation::error).orEmpty()
                        } catch (cancelled: CancellationException) {
                            message = "Verificação cancelada."
                            throw cancelled
                        } catch (_: Exception) {
                            message = "Não foi possível ler os arquivos selecionados. Confira a pasta e sua permissão."
                        } finally {
                            busy = false
                            progress = null
                        }
                    }
                }
            },
        ) { Text(if (busy) "Cancelar verificação" else "Verificar arquivos") }
    }
}
