package com.reivex.browser.downloads

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

private data class PendingIntegrityExport(
    val report: DownloadIntegrityReport,
    val input: Uri?,
)

internal data class IntegrityReportExportUi(
    val busy: Boolean,
    val saving: Boolean,
    val message: String,
    val failed: Boolean,
    val clearMessage: () -> Unit,
    val start: (DownloadIntegrityReport, Uri?) -> Unit,
)

@Composable
internal fun rememberIntegrityReportExport(): IntegrityReportExportUi {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    // Keep the temporary document result and digest data only in memory.
    var pending by remember { mutableStateOf<PendingIntegrityExport?>(null) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val item = pending
        pending = null
        if (item != null && result.resultCode == Activity.RESULT_OK) {
            val destination = result.data?.data
            if (destination == null || destination.scheme != "content" || destination == item.input) {
                failed = true
                message = "O seletor não retornou um novo documento para salvar."
            } else {
                saving = true
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        runInterruptible(Dispatchers.IO) {
                            item.report.save { resolver.openOutputStream(destination, "wt") ?: throw IOException() }
                        }
                        message = "Relatório salvo no local escolhido."
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed = true
                        message = "Não foi possível salvar o relatório. O documento de destino pode estar incompleto."
                    } finally {
                        saving = false
                    }
                }
            }
        }
    }
    return IntegrityReportExportUi(
        busy = pending != null || saving,
        saving = saving,
        message = message,
        failed = failed,
        clearMessage = {
            message = ""
            failed = false
        },
        start = { report, input ->
            if (pending == null && !saving) {
                message = ""
                failed = false
                pending = PendingIntegrityExport(report, input)
                try {
                    picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TITLE, report.suggestedFileName)
                        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                    })
                } catch (_: ActivityNotFoundException) {
                    pending = null
                    failed = true
                    message = "O seletor de arquivos do Android não está disponível."
                } catch (_: SecurityException) {
                    pending = null
                    failed = true
                    message = "A permissão para abrir o seletor de destino não está disponível."
                }
            }
        },
    )
}

@Composable
internal fun IntegrityReportExportControl(
    export: IntegrityReportExportUi,
    report: DownloadIntegrityReport?,
    input: Uri?,
) {
    if (report != null) {
        OutlinedButton(enabled = !export.busy, onClick = { export.start(report, input) }) {
            Text("Salvar relatório TXT")
        }
        Text(
            "O relatório não inclui nomes nem caminhos dos arquivos.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (export.saving) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (export.message.isNotEmpty()) Text(
        export.message,
        color = if (export.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
