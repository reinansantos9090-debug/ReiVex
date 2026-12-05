package com.reivex.browser.downloads

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

private class IntegritySelection(val uri: Uri)

@Composable
internal fun DownloadIntegrityScreen(onBack: () -> Unit) {
    var sfvScreen by remember { mutableStateOf(false) }
    var metalinkScreen by remember { mutableStateOf(false) }
    if (metalinkScreen) {
        MetalinkLocalVerificationScreen(onBack = { metalinkScreen = false })
        return
    }
    if (sfvScreen) {
        DownloadIntegritySfvScreen(onBack = { sfvScreen = false })
        return
    }
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    // Content URIs and filenames stay in memory. Never persist or log the document grant.
    var selection by remember { mutableStateOf<IntegritySelection?>(null) }
    var fileName by remember { mutableStateOf<String?>(null) }
    var expected by remember { mutableStateOf("") }
    var expectedTooLong by remember { mutableStateOf(false) }
    var digest by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var calculation by remember { mutableStateOf<Job?>(null) }
    var failure by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    val reportExport = rememberIntegrityReportExport()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val uri = result.data?.data
            if (uri?.scheme == "content") {
                selection = IntegritySelection(uri)
                fileName = null
                digest = null
                failure = ""
                feedback = ""
                reportExport.clearMessage()
            } else {
                failure = "O seletor não retornou um arquivo legível."
            }
        }
    }
    LaunchedEffect(selection) {
        val selected = selection ?: return@LaunchedEffect
        fileName = try {
            runInterruptible(Dispatchers.IO) {
                resolver.query(selected.uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) safeDownloadIntegrityName(cursor.getString(0)) else null }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    fun startHash() {
        val selected = selection ?: return
        if (reading || reportExport.busy || digest != null) return
        focus.clearFocus()
        failure = ""
        feedback = ""
        reading = true
        // Install cleanup before an immediate cancellation can reach the job.
        calculation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val active = currentCoroutineContext()
                val value = runInterruptible(Dispatchers.IO) {
                    val input = resolver.openInputStream(selected.uri) ?: throw IllegalStateException()
                    input.use { calculateDownloadSha256(it, checkActive = { active.ensureActive() }) }
                }
                digest = value
            } catch (cancelled: CancellationException) {
                feedback = "Cálculo cancelado."
                throw cancelled
            } catch (_: SecurityException) {
                failure = "A permissão de leitura não está mais disponível. Escolha o arquivo novamente."
            } catch (_: Exception) {
                failure = "Não foi possível ler este arquivo. Confira se ele ainda está disponível e tente novamente."
            } finally {
                reading = false
                cancelling = false
            }
        }
    }

    fun cancelHash() {
        if (reading && !cancelling) {
            cancelling = true
            calculation?.cancel()
        }
    }

    fun back() {
        if (reading) cancelHash() else if (!reportExport.busy) onBack()
    }

    BackHandler(onBack = ::back)

    Column(Modifier.fillMaxSize().imePadding()) {
        VexScreenHeader(
            title = "Integridade",
            subtitle = "Calcule e compare o SHA-256 de um arquivo.",
            onBack = ::back,
        )
        if (reading) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(onClick = { sfvScreen = true }, enabled = !reading && !reportExport.busy) { Text("Verificar lista SFV") }
            OutlinedButton(onClick = { metalinkScreen = true }, enabled = !reading && !reportExport.busy) { Text("Verificar arquivo com Metalink") }
            VexSectionLabel("Arquivo", if (selection == null) "Nenhum arquivo selecionado." else fileName ?: "Arquivo selecionado")
            OutlinedButton(
                onClick = {
                    focus.clearFocus()
                    try {
                        picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                        })
                    } catch (_: android.content.ActivityNotFoundException) {
                        failure = "O seletor de arquivos do Android não está disponível."
                    }
                },
                enabled = !reading && !reportExport.busy,
            ) {
                Icon(Icons.Filled.FolderOpen, null, Modifier.padding(end = 8.dp))
                Text(if (selection == null) "Escolher arquivo" else "Trocar arquivo")
            }
            Text(
                "O ReiVex só lê o arquivo selecionado. Não o modifica nem o envia.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            VexSectionLabel("Comparar com a referência", "Opcional. Use o SHA-256 fornecido pela fonte original.")
            val invalid = expectedTooLong || (expected.isNotBlank() && normalizeExpectedSha256(expected) == null)
            OutlinedTextField(
                value = expected,
                onValueChange = {
                    reportExport.clearMessage()
                    expectedTooLong = it.length > 256
                    expected = if (expectedTooLong) "" else it
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !reportExport.busy,
                label = { Text("SHA-256 esperado") },
                isError = invalid,
                singleLine = true,
                supportingText = {
                    Text(if (invalid) "Informe exatamente 64 caracteres de 0 a 9 ou A a F."
                        else "Você pode colar o valor antes ou depois de calcular.")
                },
            )
            if (reading) Text(
                if (cancelling) "Cancelando a leitura…" else "Lendo o arquivo… arquivos grandes podem levar mais tempo.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (failure.isNotBlank()) Text(failure, color = MaterialTheme.colorScheme.error)
            if (feedback.isNotBlank()) Text(feedback, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val value = digest
            if (value != null) {
                VexSectionLabel("SHA-256 calculado")
                Text(
                    value,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    overflow = TextOverflow.Clip,
                )
                when (if (invalid) DownloadIntegrityMatch.INVALID_EXPECTED_HASH else compareDownloadSha256(value, expected)) {
                    DownloadIntegrityMatch.MATCH -> Text("O arquivo corresponde ao SHA-256 informado.",
                        color = MaterialTheme.colorScheme.primary)
                    DownloadIntegrityMatch.MISMATCH -> Text("O arquivo não corresponde ao SHA-256 informado.",
                        color = MaterialTheme.colorScheme.error)
                    DownloadIntegrityMatch.INVALID_EXPECTED_HASH, DownloadIntegrityMatch.NO_EXPECTED_HASH -> Unit
                }
                OutlinedButton(enabled = !reportExport.busy, onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("SHA-256", value))
                        feedback = "SHA-256 copiado."
                    } else feedback = "Não foi possível copiar o SHA-256."
                }) {
                    Icon(Icons.Filled.ContentCopy, null, Modifier.padding(end = 8.dp))
                    Text("Copiar SHA-256")
                }
                val report = remember(value, expected, invalid) {
                    if (invalid) null else DownloadIntegrityReport.sha256(value, expected)
                }
                IntegrityReportExportControl(reportExport, report, selection?.uri)
            }
        }
        if (digest == null) Button(
            onClick = { if (reading) cancelHash() else startHash() },
            enabled = selection != null && !cancelling && !reportExport.busy,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        ) { Text(if (reading) "Cancelar cálculo" else "Calcular SHA-256") }
    }
}
