package com.reivex.browser.filehub.ftps

import com.reivex.browser.ui.components.VexTonalPanel
import com.reivex.browser.ui.components.VexAlertDialog
import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun FtpsBrowserScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("21") }
    var root by remember { mutableStateOf("/") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var current by remember { mutableStateOf<FtpsReadClient?>(null) }
    var children by remember { mutableStateOf(emptyList<String>()) }
    var rows by remember { mutableStateOf(emptyList<FtpsEntry>()) }
    var selected by remember { mutableStateOf<FtpsFile?>(null) }
    var pending by remember { mutableStateOf<File?>(null) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun disconnect() {
        current?.close()
        current = null
        children = emptyList()
        rows = emptyList()
        password = ""
        selected = null
    }
    fun abandon() {
        operation?.cancel()
        pending?.delete()
        pending = null
        disconnect()
    }
    fun back() { abandon(); onBack() }

    DisposableEffect(Unit) { onDispose { abandon() } }
    BackHandler { back() }

    fun perform(label: String, endSessionOnFailure: Boolean = true, action: suspend () -> Unit) {
        if (operation != null) return
        status = label
        error = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
            } catch (_: TimeoutCancellationException) {
                if (endSessionOnFailure) disconnect()
                error = FtpsProblem.TIMEOUT.explanation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: FtpsReadException) {
                if (endSessionOnFailure) disconnect()
                error = failure.problem.explanation()
            } catch (_: IOException) {
                if (endSessionOnFailure) disconnect()
                error = FtpsProblem.STORAGE.explanation()
            } catch (_: SecurityException) {
                if (endSessionOnFailure) disconnect()
                error = FtpsProblem.STORAGE.explanation()
            } catch (_: Exception) {
                if (endSessionOnFailure) disconnect()
                error = "Não foi possível concluir a operação FTPS."
            } finally {
                if (status == label) status = null
                operation = null
            }
        }
        operation = job
        job.start()
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = pending ?: return@rememberLauncherForActivityResult
        pending = null
        if (uri?.scheme != "content" || operation != null) {
            file.delete()
            status = "O arquivo não foi salvo."
            return@rememberLauncherForActivityResult
        }
        perform("Salvando o arquivo…", endSessionOnFailure = false) {
            var opened = false
            var complete = false
            try {
                withContext(Dispatchers.IO) {
                    file.inputStream().use { input ->
                        val target = context.contentResolver.openOutputStream(uri) ?: throw IOException()
                        opened = true
                        target.use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val length = input.read(buffer)
                                if (length < 0) break
                                output.write(buffer, 0, length)
                            }
                        }
                    }
                    complete = true
                }
                status = "Arquivo salvo."
            } finally {
                val incomplete = withContext(NonCancellable + Dispatchers.IO) {
                    file.delete()
                    opened && !complete && !deleteFtpsNewDocument(context.contentResolver, uri)
                }
                if (incomplete) status = "Pode ter ficado um documento incompleto no destino."
            }
        }
    }

    fun connect() {
        val endpoint = FtpsEndpoint.parse(host, port, root)
        if (endpoint == null || !ftpsCredential(username) || !ftpsCredential(password)) {
            error = "Confira o servidor, a porta, a pasta absoluta, o usuário e a senha."
            return
        }
        val user = username
        val secret = password
        password = ""
        perform("Verificando o servidor e abrindo a pasta…") {
            val client = FtpsReadClient(endpoint)
            var handedOff = false
            try {
                rows = client.connect(user, secret)
                current = client
                handedOff = true
                username = ""
            } finally {
                if (!handedOff) client.close()
            }
        }
    }

    fun navigate(path: List<String>) {
        val client = current ?: return
        perform("Abrindo a pasta…") {
            rows = client.list(path)
            children = path
        }
    }

    fun stage(reviewed: FtpsFile) {
        val client = current ?: return
        val reviewedFolder = children
        selected = null
        perform("Recebendo o arquivo protegido…") {
            var staged: File? = null
            var handedOff = false
            try {
                withContext(Dispatchers.IO) {
                    val directory = File(context.cacheDir, "ftps-exports").apply { mkdirs() }
                    val now = System.currentTimeMillis()
                    directory.listFiles { f -> f.name.startsWith("incoming-") && f.name.endsWith(".tmp") }
                        ?.forEach { if (now - it.lastModified() > 24 * 60 * 60 * 1000L) it.delete() }
                    val file = File.createTempFile("incoming-", ".tmp", directory)
                    staged = file
                    file.outputStream().use { client.fetch(reviewedFolder, reviewed, it) }
                }
                pending = checkNotNull(staged)
                save.launch(reviewed.name)
                handedOff = true
                status = "Escolha onde salvar o arquivo."
            } finally {
                if (!handedOff) {
                    pending = null
                    withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
                }
            }
        }
    }

    val available = operation == null && pending == null
    Column(Modifier.fillMaxSize().imePadding()) {
        VexScreenHeader("FTPS", "Navegue e salve arquivos de um servidor autorizado", onBack = ::back)
        if (operation != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (current == null) {
                item {
                    VexSectionLabel("Conexão protegida", "FTPS explícito com certificado válido. Não usa FTP sem proteção.")
                }
                item {
                    OutlinedTextField(host, { host = it.take(253) }, Modifier.fillMaxWidth(), enabled = available,
                        label = { Text("Servidor") }, singleLine = true)
                }
                item {
                    OutlinedTextField(port, { port = it.take(5) }, Modifier.fillMaxWidth(), enabled = available,
                        label = { Text("Porta") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                item {
                    OutlinedTextField(root, { root = it.take(4096) }, Modifier.fillMaxWidth(), enabled = available,
                        label = { Text("Pasta no servidor") }, singleLine = true)
                }
                item {
                    OutlinedTextField(username, { username = it.take(256) }, Modifier.fillMaxWidth(), enabled = available,
                        label = { Text("Usuário") }, singleLine = true)
                }
                item {
                    OutlinedTextField(password, { password = it.take(256) }, Modifier.fillMaxWidth(), enabled = available,
                        label = { Text("Senha") }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                }
                item { Button(onClick = ::connect, enabled = available) { Text("Conectar") } }
            } else {
                item {
                    Text((root.trimEnd('/') + "/" + children.joinToString("/")).trimEnd('/').ifEmpty { "/" },
                        style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row {
                        if (children.isNotEmpty()) TextButton(onClick = { navigate(children.dropLast(1)) },
                            enabled = available) { Text("Pasta anterior") }
                        TextButton(onClick = { disconnect(); status = null }, enabled = available) { Text("Desconectar") }
                    }
                }
                if (rows.isEmpty()) item { Text("Nenhum item compatível nesta pasta.") }
                items(rows, key = { it.name }) { entry ->
                    VexTonalPanel(verticalSpacing = 4.dp) {
                        Text(entry.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (entry is FtpsFolder) TextButton(enabled = available, onClick = { navigate(children + entry.name) }) {
                            Text("Abrir pasta")
                        } else if (entry is FtpsFile) {
                            Text(Formatter.formatFileSize(context, entry.size), style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = available, onClick = { selected = entry }) { Text("Salvar arquivo") }
                        }
                    }
                }
            }
            item {
                if (operation != null) TextButton(onClick = {
                    abandon()
                    status = "Operação cancelada."
                }) { Text("Cancelar operação") }
                status?.let { Text(it) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    selected?.let { reviewed ->
        VexAlertDialog(
            onDismissRequest = { selected = null },
            title = { Text("Salvar arquivo por FTPS?") },
            text = { Text("${reviewed.name}\n${Formatter.formatFileSize(context, reviewed.size)}") },
            confirmButton = { TextButton(onClick = { stage(reviewed) }) { Text("Receber arquivo") } },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Cancelar") } },
        )
    }
}

private fun deleteFtpsNewDocument(resolver: ContentResolver, uri: Uri): Boolean =
    runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)

private fun FtpsProblem.explanation(): String = when (this) {
    FtpsProblem.SETTINGS -> "Confira as informações de conexão."
    FtpsProblem.TLS -> "Não foi possível confirmar uma conexão FTPS protegida com o servidor."
    FtpsProblem.AUTH -> "O servidor recusou a autenticação."
    FtpsProblem.DIRECTORY -> "O servidor não confirmou a pasta escolhida."
    FtpsProblem.LISTING -> "A lista de arquivos não é compatível com o ReiVex."
    FtpsProblem.CHANGED -> "O arquivo mudou ou chegou incompleto. Abra a pasta e tente novamente."
    FtpsProblem.TRANSFER -> "O servidor recusou ou interrompeu a transferência FTPS. Confira se ele usa EPSV, MLSD e canal de dados protegido."
    FtpsProblem.STORAGE -> "Não foi possível preparar ou salvar o arquivo neste aparelho."
    FtpsProblem.TIMEOUT -> "O servidor demorou para responder."
}
