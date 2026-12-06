package com.reivex.browser.filehub.sftp

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.reivex.browser.downloads.DownloadScheduling
import com.reivex.browser.downloads.DownloadStore
import com.reivex.browser.ui.components.VexScreenHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private class SftpQueueSession(val username: String, val scope: UUID)
private class SftpQueueDraft(val source: SftpQueuedSource, val tree: Uri)

private const val SFTP_TREE_GRANTS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

/** Only a successful result granting both operations may become an SFTP queue destination. */
internal fun sftpQueueDestination(resultCode: Int, data: Intent?): Uri? {
    if (resultCode != Activity.RESULT_OK || data == null || (data.flags and SFTP_TREE_GRANTS) != SFTP_TREE_GRANTS) {
        return null
    }
    return data.data?.takeIf {
        it.scheme == "content" && !it.authority.isNullOrBlank() && it.query == null && it.fragment == null &&
            it.pathSegments.size == 2 && DocumentsContract.isTreeUri(it)
    }
}

@Composable
internal fun SftpBrowserScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("22") }
    var fingerprint by remember { mutableStateOf("") }
    var keyType by remember { mutableStateOf(SftpHostKeyType.ECDSA) }
    var directory by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    // Use ephemeral state only: rotation, process death, and leaving the screen clear credentials.
    var password by remember { mutableStateOf("") }
    var verified by remember { mutableStateOf<VerifiedSftpEndpoint?>(null) }
    var authorizedRoot by remember { mutableStateOf<SftpPath?>(null) }
    var active by remember { mutableStateOf<SftpReadConnection?>(null) }
    var currentFolder by remember { mutableStateOf<SftpPath?>(null) }
    var listing by remember { mutableStateOf(SftpListing(emptyList(), false)) }
    var selected by remember { mutableStateOf<SftpEntry?>(null) }
    var pickerOpen by remember { mutableStateOf(false) }
    // Never retain the login password or restore queue authorization after recreation.
    var queueSession by remember { mutableStateOf<SftpQueueSession?>(null) }
    var pickingQueueSource by remember { mutableStateOf<SftpQueuedSource?>(null) }
    var queueDraft by remember { mutableStateOf<SftpQueueDraft?>(null) }
    var queuePassword by remember { mutableStateOf("") }
    var addingToQueue by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf<SftpEntry?>(null) }
    val bytesWritten = remember { AtomicLong(0L) }
    var visibleBytes by remember { mutableLongStateOf(0L) }

    DisposableEffect(active) {
        val connection = active
        onDispose { connection?.close() }
    }
    LaunchedEffect(saving) {
        while (saving != null) {
            visibleBytes = bytesWritten.get()
            delay(250)
        }
    }

    fun dismissQueueDraft() {
        queueDraft = null
        queuePassword = ""
    }

    // Leaving the foreground discards a draft consent dialog and any password entered in it.
    // The folder picker may survive while its password-free source selection is pending.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { dismissQueueDraft() }

    fun disconnect() {
        active?.close()
        active = null
        verified = null
        authorizedRoot = null
        queueSession = null
        if (pickingQueueSource != null) pickerOpen = false
        pickingQueueSource = null
        dismissQueueDraft()
        username = ""
        password = ""
        selected = null
        currentFolder = null
        listing = SftpListing(emptyList(), false)
    }

    fun perform(label: String, work: suspend () -> Unit) {
        if (operation != null) return
        busy = label
        error = null
        status = null
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: SftpReadException) {
                if (failure.reason in setOf(SftpFailure.KEY_MISMATCH, SftpFailure.TIMEOUT)) disconnect()
                error = failure.reason.explanation()
            } catch (_: Exception) {
                error = "Não foi possível concluir a operação SFTP."
            } finally {
                busy = null
                operation = null
            }
        }
        operation = job
        job.start()
    }

    fun verifyServer() {
        val endpoint = SftpEndpoint.parse(host, port, fingerprint, keyType)
        val root = SftpPath.parse(directory)
        if (endpoint == null || root == null) {
            error = "Confira o servidor, a porta, a impressão digital SHA256 e o caminho absoluto da pasta."
            return
        }
        perform("Verificando a identidade do servidor…") {
            val identity = VerifiedSftpEndpoint.verify(endpoint)
            authorizedRoot = root
            verified = identity
        }
    }

    fun connect() {
        val identity = verified ?: return
        val root = authorizedRoot ?: return
        if (username.isBlank() || password.isEmpty()) {
            error = "Informe o usuário e a senha da conta SFTP."
            return
        }
        perform("Abrindo a pasta autorizada…") {
            val account = username
            val temporaryPassword = password.toByteArray(Charsets.UTF_8)
            password = ""
            val (connection, initialListing) = SftpReadConnection.connect(identity, root, account, temporaryPassword)
            active = connection
            queueSession = SftpQueueSession(account, UUID.randomUUID())
            currentFolder = root
            listing = initialListing
            username = ""
        }
    }

    fun openFolder(folder: SftpPath) {
        val connection = active ?: return
        perform("Carregando pasta…") {
            listing = connection.list(folder)
            currentFolder = folder
        }
    }

    suspend fun discardNewDocument(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            DocumentsContract.isDocumentUri(context, uri) &&
                DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)
    }

    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val reviewed = selected
        val connection = active
        val uri = result.data?.data?.takeIf { it.scheme == "content" }
        selected = null
        pickerOpen = false
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@rememberLauncherForActivityResult

        perform("Salvando o arquivo…") {
            if (reviewed == null || connection == null) {
                discardNewDocument(uri)
                throw SftpReadException(SftpFailure.CONNECT)
            }
            saving = reviewed
            bytesWritten.set(0L)
            visibleBytes = 0L
            try {
                val count = connection.save(reviewed, openDestination = {
                    context.contentResolver.openOutputStream(uri, "wt")
                        ?: throw SftpReadException(SftpFailure.STORAGE)
                }, progress = bytesWritten::set)
                status = "Arquivo salvo (" + Formatter.formatFileSize(context, count) + ")."
            } catch (cancelled: CancellationException) {
                // A provider may still be unwinding its write. Do not race it with a delete.
                throw cancelled
            } catch (failure: SftpReadException) {
                if (failure.reason != SftpFailure.TIMEOUT && discardNewDocument(uri)) throw failure
                if (failure.reason == SftpFailure.TIMEOUT) disconnect()
                error = failure.reason.explanation() + " Confira se ficou um documento incompleto no destino."
            } finally {
                saving = null
            }
        }
    }

    val pickQueueDestination = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val source = pickingQueueSource
        pickingQueueSource = null
        // An old picker result after rotation or disconnect doesn't grant access or add a task.
        if (source == null || queueSession?.scope != source.credentialScope || active == null) {
            return@rememberLauncherForActivityResult
        }
        pickerOpen = false
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val tree = sftpQueueDestination(result.resultCode, result.data)
        if (tree == null) {
            error = "Escolha uma pasta que permita leitura e gravação."
            return@rememberLauncherForActivityResult
        }
        queueDraft = SftpQueueDraft(source, tree)
    }

    fun addToQueue(draft: SftpQueueDraft) {
        if (operation != null || queueDraft !== draft) return
        val login = queueSession
        val request = login?.takeIf { active != null && it.scope == draft.source.credentialScope }
            ?.let { SftpQueuedSecret.create(draft.source, it.username, queuePassword) }
        if (request == null) {
            queuePassword = ""
            error = "Confira a senha da conta SFTP ou reconecte para autorizar esta tarefa."
            if (login?.scope != draft.source.credentialScope || active == null) dismissQueueDraft()
            return
        }
        dismissQueueDraft()
        addingToQueue = true
        perform("Adicionando à fila…") {
            try {
                withContext(Dispatchers.IO) {
                    val folder = DocumentFile.fromTreeUri(context, draft.tree)
                    if (folder == null || !folder.isDirectory || !folder.canRead() || !folder.canWrite()) {
                        throw SftpReadException(SftpFailure.STORAGE)
                    }
                    try {
                        context.contentResolver.takePersistableUriPermission(draft.tree, SFTP_TREE_GRANTS)
                    } catch (_: SecurityException) {
                        throw SftpReadException(SftpFailure.STORAGE)
                    }
                }
                if (queueSession?.scope != request.source.credentialScope || active == null) return@perform
                DownloadStore(context).enqueueReviewedSftp(request, draft.tree.toString())
                status = "Arquivo SFTP na fila de Downloads."
                try {
                    DownloadScheduling.schedule(context, userInitiated = true, ensureSuccessor = true)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "Arquivo SFTP na fila. Abra Downloads para iniciar a tarefa."
                }
            } finally {
                addingToQueue = false
            }
        }
    }

    fun leaveOrCancel() {
        if (addingToQueue) return
        if (operation != null) {
            val saveWasActive = saving != null
            operation?.cancel()
            disconnect()
            error = if (saveWasActive) "Transferência cancelada. Confira se ficou um documento incompleto no destino."
                else "Conexão cancelada."
            return
        }
        disconnect()
        onBack()
    }

    BackHandler {
        val parent = active?.root?.let { root -> currentFolder?.parentWithin(root) }
        when {
            operation != null -> leaveOrCancel()
            queueDraft != null -> dismissQueueDraft()
            pickerOpen -> Unit
            selected != null -> selected = null
            parent != null -> openFolder(parent)
            else -> leaveOrCancel()
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        VexScreenHeader("SFTP", "Arquivos de um servidor autorizado", onBack = ::leaveOrCancel)
        val blocked = operation != null || pickerOpen
        val connection = active
        when {
            connection != null -> {
                val folder = currentFolder
                val parent = folder?.parentWithin(connection.root)
                Text(folder?.absolute.orEmpty(), style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = !blocked && parent != null, onClick = { parent?.let(::openFolder) }) {
                        Text("Pasta acima")
                    }
                    TextButton(enabled = !blocked, onClick = { folder?.let(::openFolder) }) { Text("Atualizar") }
                    TextButton(enabled = !blocked, onClick = ::disconnect) { Text("Desconectar") }
                }
                if (listing.truncated) {
                    Text("Lista parcial por segurança. Para procurar outros arquivos, conecte a subpasta diretamente.")
                } else if (listing.entries.isEmpty()) {
                    Text("Nenhum arquivo comum ou pasta disponível aqui.")
                }
                HorizontalDivider()
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(listing.entries, key = { it.path.absolute }) { item ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(item.name)
                                Text(
                                    if (item.isDirectory) "Pasta" else item.size?.let { Formatter.formatFileSize(context, it) }
                                        ?: "Tamanho desconhecido",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            TextButton(enabled = !blocked, onClick = {
                                if (item.isDirectory) openFolder(item.path) else selected = item
                            }) {
                                Text(if (item.isDirectory) "Abrir" else "Salvar")
                            }
                        }
                    }
                }
            }
            verified != null -> Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Identidade confirmada para " + verified?.endpoint?.pinScope + ". Esta conexão não salva sua senha.")
                SftpField(username, { username = it.take(256) }, "Usuário", blocked)
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it.take(1_024) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !blocked,
                    label = { Text("Senha") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !blocked, onClick = ::connect) { Text("Conectar") }
                    TextButton(enabled = !blocked, onClick = { disconnect(); error = null; status = null }) {
                        Text("Alterar servidor")
                    }
                }
            }
            else -> Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Use uma conta restrita à pasta compartilhada. Obtenha a impressão digital SHA256 da chave ECDSA P-256 ou RSA com o administrador, por um canal confiável.")
                SftpField(host, { host = it.take(255) }, "Servidor", blocked)
                SftpField(port, { port = it.take(5) }, "Porta", blocked, KeyboardType.Number)
                SftpField(directory, { directory = it.take(4096) }, "Pasta autorizada (ex.: /arquivos)", blocked)
                Text("Tipo da chave do servidor")
                Column {
                    SftpHostKeyType.entries.forEach { type ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = keyType == type, onClick = { keyType = type }, enabled = !blocked)
                            Text(if (type == SftpHostKeyType.ECDSA) "ECDSA P-256" else "RSA (SHA-2)")
                        }
                    }
                }
                SftpField(fingerprint, { fingerprint = it.take(80) }, "Impressão digital SHA256", blocked)
                Button(enabled = !blocked, onClick = ::verifyServer) { Text("Verificar servidor") }
            }
        }

        busy?.let { label ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (saving == null) CircularProgressIndicator()
                Text(label, Modifier.weight(1f))
                if (!addingToQueue) TextButton(onClick = ::leaveOrCancel) { Text("Cancelar") }
            }
            saving?.size?.takeIf { it > 0 }?.let { size ->
                LinearProgressIndicator(progress = { (visibleBytes.toDouble() / size).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth())
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
        status?.let { Text(it, modifier = Modifier.padding(top = 8.dp)) }
    }

    selected?.takeUnless { pickerOpen || operation != null || queueDraft != null }?.let { item ->
        val login = queueSession
        val connection = active
        val endpoint = verified?.endpoint
        val queueSource = if (login != null && connection != null && endpoint != null) {
            SftpQueuedSource.review(endpoint, connection.root, item, login.scope)
        } else null
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text("Salvar arquivo") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.name + "\n\nEscolha um destino para salvar agora, sem usar a fila de Downloads.")
                    if (queueSource != null) {
                        TextButton(onClick = {
                            pickingQueueSource = queueSource
                            pickerOpen = true
                            selected = null
                            error = null
                            status = null
                            try {
                                pickQueueDestination.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                                    addFlags(SFTP_TREE_GRANTS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                                        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                                })
                            } catch (_: ActivityNotFoundException) {
                                pickingQueueSource = null
                                pickerOpen = false
                                error = "O seletor de pastas do Android não está disponível."
                            } catch (_: SecurityException) {
                                pickingQueueSource = null
                                pickerOpen = false
                                error = "O Android não permitiu abrir o seletor de pastas."
                            }
                        }) { Text("Adicionar à fila") }
                    } else {
                        Text("A fila aceita arquivos não vazios de até 256 MiB, com tamanho e modificação conhecidos.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pickerOpen = true
                    val extension = item.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                        ?: "application/octet-stream"
                    try {
                        createDocument.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = mime
                            putExtra(Intent.EXTRA_TITLE, item.name)
                        })
                    } catch (_: ActivityNotFoundException) {
                        pickerOpen = false
                        selected = null
                        error = "O seletor de arquivos do Android não está disponível."
                    }
                }) { Text("Escolher destino") }
            },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Cancelar") } },
        )
    }

    queueDraft?.takeUnless { pickerOpen || operation != null }?.let { draft ->
        AlertDialog(
            onDismissRequest = ::dismissQueueDraft,
            title = { Text("Autorizar download SFTP na fila") },
            text = {
                Column(
                    Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(draft.source.reviewed.name)
                    Text("O ReiVex guarda a senha criptografada apenas para esta tarefa e a descarta ao concluir ou cancelar. Se a transferência for interrompida, o arquivo será baixado desde o início.")
                    OutlinedTextField(
                        value = queuePassword,
                        onValueChange = { queuePassword = it.take(1_024); error = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Digite novamente a senha SFTP") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = queuePassword.isNotEmpty(), onClick = { addToQueue(draft) }) {
                    Text("Autorizar e adicionar")
                }
            },
            dismissButton = { TextButton(onClick = ::dismissQueueDraft) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun SftpField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    blocked: Boolean,
    keyboardType: KeyboardType = KeyboardType.Uri,
) {
    OutlinedTextField(value, onValueChange, Modifier.fillMaxWidth(), enabled = !blocked,
        label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = keyboardType))
}

private fun SftpFailure.explanation(): String = when (this) {
    SftpFailure.INVALID_SETTINGS -> "Confira os dados de acesso."
    SftpFailure.KEY_MISMATCH -> "A identidade do servidor não confere. Confirme a impressão digital com o administrador."
    SftpFailure.CONNECT -> "Não foi possível conectar. Confira a rede, a porta e a compatibilidade da chave SSH."
    SftpFailure.SIGN_IN -> "Não foi possível entrar. Confira a senha e se o servidor aceita autenticação por senha."
    SftpFailure.PATH -> "A pasta ou o arquivo está indisponível ou fora da pasta autorizada."
    SftpFailure.CHANGED -> "Não foi possível confirmar o tamanho ou o arquivo mudou. Atualize a pasta e tente de novo."
    SftpFailure.TRANSFER -> "A transferência foi interrompida. Confira a conexão e tente novamente."
    SftpFailure.STORAGE -> "Não foi possível gravar no destino escolhido."
    SftpFailure.TIMEOUT -> "O servidor demorou para responder. A conexão foi encerrada."
}
