package com.reivex.browser.portability

import com.reivex.browser.ui.components.VexAlertDialog
import com.reivex.browser.ui.components.VexSectionLabel
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import com.reivex.browser.downloads.DownloadQueuePortable
import com.reivex.browser.downloads.DownloadStore
import com.reivex.browser.downloads.PortableDownloadTask
import com.reivex.browser.downloads.ReiVexPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep only the in-flight picker password across configuration changes, never in saved state. */
internal class TransferBackupPickerSecret : ViewModel() {
    private var pending: CharArray? = null

    fun put(value: CharArray) {
        clear()
        pending = value
    }

    fun take(): CharArray? = pending.also { pending = null }

    fun clear() { take()?.fill('\u0000') }

    override fun onCleared() { clear() }
}

private fun Context.backupPickerActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.takeIf { it !== this }?.backupPickerActivity()
    else -> null
}

@Composable
internal fun TransferPreferencesBackupScreen(onBack: () -> Unit) {
    val currentContext = LocalContext.current
    val app = currentContext.applicationContext
    val prefs = remember(app) { ReiVexPreferences(app) }
    val scope = rememberCoroutineScope()
    val downloads = remember(app) { DownloadStore(app) }
    var queuePreview by remember { mutableStateOf<List<PortableDownloadTask>?>(null) }
    var passwordAction by remember { mutableStateOf<String?>(null) }
    var password by remember { mutableStateOf("") }
    val activity = remember(currentContext) { currentContext.backupPickerActivity() }
    val pickerSecret = remember(activity) {
        activity?.let { ViewModelProvider(it)[TransferBackupPickerSecret::class.java] } ?: TransferBackupPickerSecret()
    }
    androidx.compose.runtime.DisposableEffect(pickerSecret, activity) {
        onDispose { if (activity?.isChangingConfigurations != true) pickerSecret.clear() }
    }
    var preview by remember { mutableStateOf<Map<String, String>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    fun runWork(operation: suspend () -> String?): kotlinx.coroutines.Job? {
        if (busy) return null
        busy = true
        status = null
        return scope.launch {
            try {
                status = operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (invalid: IllegalArgumentException) {
                status = invalid.message?.take(96) ?: "O arquivo não é um preset compatível."
            } catch (_: Exception) {
                status = "Não foi possível ler ou salvar esse backup."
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
    val exportQueue = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val secret = pickerSecret.take()
        if (uri == null || busy) secret?.fill('\u0000')
        else if (secret == null) status = "A sessão do seletor expirou. Informe a senha novamente."
        else runWork {
            try {
                val snapshot = downloads.portableQueueSnapshot()
                withContext(Dispatchers.IO) {
                    val bytes = DownloadQueuePortable.encode(snapshot, secret)
                    try { checkNotNull(app.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) } }
                    finally { bytes.fill(0) }
                }
                "Backup protegido salvo: ${snapshot.tasks.size} tarefas; ${snapshot.excluded} registros com sessão ou sem suporte ficaram de fora." +
                    if (snapshot.unreadable > 0) " Registros ilegíveis não incluídos: ${snapshot.unreadable}. Eles continuam na fila original." else ""
            } finally { secret.fill('\u0000') }
        }?.invokeOnCompletion { secret.fill('\u0000') }
    }
    val importQueue = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val secret = pickerSecret.take()
        if (uri == null || busy) secret?.fill('\u0000')
        else if (secret == null) status = "A sessão do seletor expirou. Informe a senha novamente."
        else runWork {
            try {
                queuePreview = withContext(Dispatchers.IO) {
                    checkNotNull(app.contentResolver.openInputStream(uri)).use { DownloadQueuePortable.decode(it, secret) }
                }
                null
            } finally { secret.fill('\u0000') }
        }?.invokeOnCompletion { secret.fill('\u0000') }
    }
    BackHandler(enabled = busy || preview != null || queuePreview != null || passwordAction != null) {
        if (!busy) { preview = null; queuePreview = null; passwordAction = null; password = "" }
    }
    PortableBackupPage("Backup da transferência", onBack, busy) {
        VexSectionLabel("Preferências de transferência")
        Text("Guarde conexões, partes, limites e tentativas num arquivo. Não inclui links, destinos, histórico, feeds ou credenciais.")
        Button(onClick = { create.launch("reivex-transferencia.json") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text("Exportar opções")
        }
        OutlinedButton(onClick = { open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Importar com prévia") }
        VexSectionLabel("Tarefas com senha")
        Text("Backup protegido de até 1.000 tarefas HTTP/HTTPS sem sessão (4 MiB). Não inclui cookies, sessões de perfis, links com parâmetros, torrents, arquivos baixados nem progresso parcial. A restauração cria tarefas pausadas no destino padrão do Android e não altera as existentes.")
        FilledTonalButton(onClick = { password = ""; passwordAction = "export" }, enabled = !busy,
            modifier = Modifier.fillMaxWidth()) { Text("Exportar tarefas com senha") }
        FilledTonalButton(onClick = { password = ""; passwordAction = "import" }, enabled = !busy,
            modifier = Modifier.fillMaxWidth()) { Text("Importar tarefas com senha") }
        status?.let { Text(it) }
    }
    preview?.let { values ->
        VexAlertDialog(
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
    passwordAction?.let { action ->
        VexAlertDialog(onDismissRequest = { passwordAction = null; password = "" },
            title = { Text(if (action == "export") "Proteger tarefas" else "Abrir backup de tarefas") },
            text = { Column {
                Text("Use uma senha de 12 a 256 caracteres. Ela não é salva e não pode ser recuperada pelo aplicativo.")
                OutlinedTextField(value = password, onValueChange = { password = it.take(256) }, singleLine = true,
                    label = { Text("Senha do backup") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
            } },
            confirmButton = { TextButton(enabled = password.length in 12..256, onClick = {
                pickerSecret.put(password.toCharArray())
                password = ""
                passwordAction = null
                try {
                    if (action == "export") exportQueue.launch("reivex-tarefas.rvqueue")
                    else importQueue.launch(arrayOf("application/octet-stream", "*/*"))
                } catch (_: Exception) {
                    pickerSecret.clear()
                    status = "O seletor de arquivos não está disponível."
                }
            }) { Text("Escolher arquivo") } },
            dismissButton = { TextButton(onClick = { passwordAction = null; password = "" }) { Text("Cancelar") } })
    }
    queuePreview?.let { tasks ->
        VexAlertDialog(onDismissRequest = { if (!busy) queuePreview = null }, title = { Text("Restaurar tarefas pausadas") },
            text = { Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState())) {
                Text("${tasks.size} tarefas. Nenhum download começa automaticamente. Links repetidos são ignorados; os registros atuais não mudam.")
                tasks.take(30).forEach { Text(it.name) }
                if (tasks.size > 30) Text("Mais ${tasks.size - 30} tarefas.")
            } },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                queuePreview = null
                runWork {
                    val result = downloads.importPortableQueue(tasks)
                    "${result.added} tarefas pausadas adicionadas; ${result.duplicates} links já existentes ignorados."
                }
            }) { Text("Restaurar pausadas") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { queuePreview = null }) { Text("Cancelar") } })
    }

}
