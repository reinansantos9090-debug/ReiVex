package com.reivex.browser.portability

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.downloads.ReiVexPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TransferPreferencesBackupScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val prefs = remember(app) { ReiVexPreferences(app) }
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<Map<String, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    fun runWork(operation: suspend () -> String?) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                status = operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalArgumentException) {
                status = invalid.message?.take(96) ?: "O arquivo não é um preset compatível."
            } catch (_: Exception) {
                status = "Não foi possível ler ou salvar esse preset."
            } finally { busy = false }
        }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runWork {
            val values = prefs.getTransferPreset()
            withContext(Dispatchers.IO) {
                checkNotNull(app.contentResolver.openOutputStream(uri, "wt"))
                    .use { it.write(TransferPreferencesBackup.encode(values)) }
            }
            "Preset salvo."
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runWork {
            preview = withContext(Dispatchers.IO) {
                checkNotNull(app.contentResolver.openInputStream(uri)).use(TransferPreferencesBackup::decode)
            }
            null
        }
    }
    BackHandler(enabled = busy || preview != null) { if (!busy) preview = null }
    PortableBackupPage("Backup da transferência", onBack, busy) {
        Text("Guarde conexões, partes, limites e tentativas num arquivo. Não inclui links, destinos, histórico, feeds ou credenciais.")
        Button(onClick = { create.launch("reivex-transferencia.json") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Exportar opções")
        }
        OutlinedButton(onClick = { open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Importar com prévia") }
        status?.let { Text(it) }
    }
    preview?.let { values ->
        AlertDialog(
            onDismissRequest = { preview = null }, title = { Text("Revisar opções") },
            text = {
                Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState())) {
                    TransferPreferencesBackup.settings.forEach { Text("${it.label}: ${values.getValue(it.key)}") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    preview = null
                    runWork { prefs.setTransferPreset(values); "Preset restaurado. Os downloads atuais não foram reiniciados." }
                }) { Text("Aplicar") }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("Cancelar") } },
        )
    }
}
