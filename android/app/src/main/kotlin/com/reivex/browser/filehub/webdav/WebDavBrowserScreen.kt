package com.reivex.browser.filehub.webdav

import com.reivex.browser.proxy.DownloadProxySettingsStore
import com.reivex.browser.proxy.DownloadProxyFailure

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import com.reivex.browser.ui.components.VexAlertDialog
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import com.reivex.browser.downloads.DOWNLOAD_DEFAULT_DESTINATION
import com.reivex.browser.downloads.DownloadScheduling
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.DownloadStore
import com.reivex.browser.downloads.selectedDownloadTree
import com.reivex.browser.downloads.ReiVexPreferences

/** The route never saves an account; queue credentials are scoped to explicitly confirmed files. */
@Composable
fun WebDavBrowserScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var directoryUrl by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var session by remember { mutableStateOf<WebDavBrowserSession?>(null) }
    var currentDirectory by remember { mutableStateOf<WebDavDirectory?>(null) }
    var entries by remember { mutableStateOf<List<WebDavEntry>>(emptyList()) }
    var selected by remember { mutableStateOf<WebDavEntry?>(null) }
    var busy by remember { mutableStateOf(false) }
    var leaveConfirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    val effectSession = session
    DisposableEffect(effectSession) {
        onDispose { effectSession?.close() }
    }

    val saveDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val activeSession = session
        val reviewedFile = selected
        if (uri == null) {
            selected = null
        } else if (activeSession == null || reviewedFile == null) {
            error = "A conexão WebDAV expirou. Conecte-se novamente."
        } else {
            val handoff = activeSession.reviewForDownload(reviewedFile)
            if (handoff == null) {
                error = "Não foi possível validar novamente esse arquivo. Atualize a pasta."
                selected = null
            } else {
                busy = true
                error = null
                status = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        activeSession.downloadTo(
                            handoff,
                            openOutput = { context.contentResolver.openOutputStream(uri, "wt") },
                            checkCancellation = { ensureActive() }
                        )
                    }
                    busy = false
                    selected = null
                    when (result) {
                        is WebDavTransferResult.Success ->
                            status = "Salvo no destino escolhido (" + result.bytesWritten + " bytes)."
                        is WebDavTransferResult.Failure ->
                            error = transferFailureMessage(result)
                    }
                }
            }
        }
    }

    fun enqueueReviewed(entry: WebDavEntry) {
        val active = session ?: return
        if (busy) return
        val request = active.reviewForDownload(entry)?.let(active::consumeForQueue)
        if (request == null) {
            error = "O arquivo não está mais disponível nesta sessão WebDAV. Atualize a pasta."
            return
        }
        busy = true
        error = null
        status = null
        scope.launch {
            try {
                val started = withContext(Dispatchers.IO) {
                    val app = context.applicationContext
                    val destination = ReiVexPreferences(app).getPreference(DOWNLOAD_DEFAULT_DESTINATION, "").orEmpty()
                    require(destination.isBlank() || selectedDownloadTree(app, destination) != null)
                    DownloadStore(app).enqueue(request.url, safeSuggestedName(request.displayName),
                        destination, "", "SHA-256", request.headers,
                        detectedSize = request.size, preserveExisting = true, webDavScope = request.scope)
                    try {
                        DownloadScheduling.schedule(app, userInitiated = true, ensureSuccessor = true)
                        DownloadSnapshots.refresh(app)
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) { false }
                }
                status = if (started) "Adicionado a Downloads. A fila inicia conforme as regras definidas."
                    else "Adicionado a Downloads. Abra a fila para conferir o início."
                selected = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível adicionar à fila. Confira se a pasta padrão de Downloads está acessível."
            } finally {
                busy = false
            }
        }
    }

    fun loadDirectory(target: WebDavDirectory, onSuccess: (List<WebDavEntry>) -> Unit = {}) {
        val active = session ?: return
        if (busy) return
        busy = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { active.list(target) }
            busy = false
            when (result) {
                is WebDavListing.Success -> {
                    currentDirectory = target
                    entries = result.entries
                    onSuccess(result.entries)
                }
                is WebDavListing.Failure -> error = listingFailureMessage(result.reason)
            }
        }
    }

    fun connect() {
        if (busy) return
        error = null
        status = null
        val useCredentials = username.isNotBlank() || password.isNotEmpty()
        if (useCredentials && (username.isBlank() || password.isEmpty())) {
            error = "Informe usuário e senha ou deixe os dois campos vazios."
            return
        }
        busy = true
        scope.launch {
            val created = try {
                val credentials = if (useCredentials) WebDavCredentials(username, password) else null
                withContext(Dispatchers.IO) {
                    val proxy = DownloadProxySettingsStore(context).openAttempt()
                    try {
                        WebDavBrowserSession(directoryUrl, credentials, null, proxy)
                    } catch (error: Exception) {
                        proxy?.close()
                        throw error
                    }
                }
            } catch (_: IllegalArgumentException) {
                null
            } catch (proxyError: DownloadProxyFailure) {
                username = ""
                password = ""
                error = proxyError.message
                busy = false
                return@launch
            }
            username = ""
            password = ""
            if (created == null) {
                busy = false
                error = "Informe o endereço HTTPS da pasta WebDAV, sem senha no endereço."
                return@launch
            }
            val root = created.root
            session = created
            currentDirectory = root
            try {
                when (val result = withContext(Dispatchers.IO) { created.list(root) }) {
                    is WebDavListing.Success -> { entries = result.entries; error = null }
                    is WebDavListing.Failure -> {
                        created.close()
                        session = null
                        currentDirectory = null
                        error = listingFailureMessage(result.reason)
                    }
                }
            } catch (cancelled: CancellationException) {
                created.close()
                throw cancelled
            } finally {
                busy = false
            }
        }
    }

    fun leaveBrowser() {
        session?.close()
        session = null
        currentDirectory = null
        entries = emptyList()
        selected = null
        onBack()
    }

    fun navigateParent() {
        val active = session ?: return
        val current = currentDirectory ?: return
        active.parent(current)?.let { loadDirectory(it) } ?: leaveBrowser()
    }

    BackHandler(enabled = true) {
        if (busy) leaveConfirm = true
        else if (selected != null) selected = null
        else if (session == null) onBack()
        else navigateParent()
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        VexScreenHeader("WebDAV", if (session == null) "Conectar pasta HTTPS" else "Pasta remota",
            onBack = { if (busy) leaveConfirm = true else leaveBrowser() })
        if (session == null) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            VexSectionLabel("Pasta autorizada", "Informe a pasta HTTPS. O ReiVex não procura servidores.")
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = directoryUrl,
                onValueChange = { directoryUrl = it.take(4096) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Endereço HTTPS da pasta") },
                singleLine = true
            )
            OutlinedTextField(
                value = username,
                onValueChange = { username = it.take(512) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Usuário (opcional)") },
                singleLine = true
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it.take(2048) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Senha (opcional)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation()
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = ::connect, enabled = !busy) { Text("Conectar") }
            }
        } else {
            val current = currentDirectory
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = ::navigateParent, enabled = !busy &&
                    current != null && session?.parent(current) != null) {
                    Text("Pasta acima")
                }
                OutlinedButton(onClick = {
                    currentDirectory?.let { loadDirectory(it) }
                }, enabled = !busy && current != null) {
                    Text("Atualizar")
                }
            }
            VexSectionLabel("Endereço atual", current?.address, modifier = Modifier.padding(vertical = 8.dp))
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(entries, key = { it.address }) { entry ->
                    Row(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, MaterialTheme.shapes.medium).padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.Icon(
                            if (entry.isCollection) Icons.Filled.FolderOpen else Icons.Filled.Folder,
                            contentDescription = null
                        )
                        Column(Modifier.weight(1f)) {
                            Text(entry.displayName, style = MaterialTheme.typography.titleSmall)
                            Text(if (entry.isCollection) "Pasta" else sizeLabel(entry.sizeBytes),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(enabled = !busy, onClick = {
                            if (entry.isCollection) {
                                val target = session?.open(entry)
                                target?.let { loadDirectory(it) }
                            } else {
                                selected = entry
                            }
                        }) {
                            Text(if (entry.isCollection) "Abrir" else "Revisar")
                        }
                    }
                }
            }
        }

        if (busy) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator()
                Text("Aguarde…")
            }
        }
        error?.let { Text(it, modifier = Modifier.padding(top = 8.dp)) }
        status?.let { Text(it, modifier = Modifier.padding(top = 8.dp)) }
    }

    if (leaveConfirm) VexAlertDialog(
        onDismissRequest = { leaveConfirm = false },
        title = { Text("Sair do WebDAV?") },
        text = { Text("A conexão será encerrada. Se estiver salvando um arquivo, a cópia pode ficar incompleta.") },
        confirmButton = { TextButton(onClick = { leaveConfirm = false; leaveBrowser() }) { Text("Sair") } },
        dismissButton = { TextButton(onClick = { leaveConfirm = false }) { Text("Continuar") } },
    )
    selected?.takeUnless { busy || leaveConfirm }?.let { entry ->
        VexAlertDialog(
            onDismissRequest = { if (!busy) selected = null },
            title = { Text("Revisar download") },
            text = {
                Text(
                    entry.displayName + "\n" + sizeLabel(entry.sizeBytes) +
                        "\n\nEscolha um destino para salvar sem guardar a senha, ou use a fila do ReiVex e a pasta padrão de Downloads." +
                        if (session?.hasQueueCredentials() == true)
                            "\nNa fila, a credencial desta tarefa é protegida no aparelho para permitir novas tentativas."
                        else ""
                )
            },
            confirmButton = {
                Column {
                    TextButton(enabled = !busy, onClick = { enqueueReviewed(entry) }) { Text("Usar fila de Downloads") }
                    TextButton(enabled = !busy, onClick = {
                        saveDocument.launch(safeSuggestedName(entry.displayName))
                    }) { Text("Escolher destino") }
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { selected = null }) { Text("Cancelar") }
            }
        )
    }
}

private fun safeSuggestedName(name: String): String =
    name.map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }
        .joinToString("")
        .take(180)
        .trim()
        .takeUnless { it.isBlank() || it == "." || it == ".." }
        ?: "download"

private fun sizeLabel(size: Long?): String =
    size?.let { String.format(Locale.getDefault(), "%,d bytes", it) } ?: "Tamanho desconhecido"

private fun listingFailureMessage(reason: WebDavFailure): String = when (reason) {
    WebDavFailure.CONNECTION_FAILED -> "Não foi possível conectar ao servidor."
    WebDavFailure.REDIRECT_REFUSED -> "O servidor pediu redirecionamento. A conexão foi interrompida."
    WebDavFailure.SERVER_REJECTED -> "O servidor recusou a listagem desta pasta."
    WebDavFailure.RESPONSE_TOO_LARGE -> "A resposta do servidor excedeu o limite de segurança."
    WebDavFailure.INVALID_RESPONSE -> "O servidor retornou uma listagem inválida."
    WebDavFailure.OUTSIDE_AUTHORIZED_DIRECTORY -> "A pasta está fora do diretório autorizado."
}

private fun transferFailureMessage(failure: WebDavTransferResult.Failure): String {
    val message = when (failure.reason) {
        WebDavTransferFailure.CONNECTION_FAILED -> "A transferência foi interrompida."
        WebDavTransferFailure.REDIRECT_REFUSED -> "O servidor pediu redirecionamento. O download foi interrompido."
        WebDavTransferFailure.SERVER_REJECTED -> "O servidor recusou o download."
        WebDavTransferFailure.SIZE_CHANGED -> "O tamanho mudou desde a revisão."
        WebDavTransferFailure.INVALID_RESPONSE -> "A resposta do servidor não pôde ser salva."
        WebDavTransferFailure.DESTINATION_UNAVAILABLE -> "Não foi possível abrir o documento escolhido para gravação."
        WebDavTransferFailure.INVALID_OR_USED_REVIEW -> "A revisão expirou. Revise o arquivo novamente."
        WebDavTransferFailure.OUTSIDE_AUTHORIZED_DIRECTORY -> "O arquivo está fora do diretório autorizado."
    }
    return if (failure.destinationMayHaveChanged) {
        "$message O documento escolhido pode ter sido alterado ou estar incompleto."
    } else message
}
