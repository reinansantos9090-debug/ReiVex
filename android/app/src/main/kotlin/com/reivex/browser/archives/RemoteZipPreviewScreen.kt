package com.reivex.browser.archives

import com.reivex.browser.ui.components.VexTonalPanel
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import java.io.InterruptedIOException
import java.io.File
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

@Composable
internal fun RemoteZipPreviewScreen(isActive: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    // User-entered links can contain private query parameters. Never put them in saved state or logs.
    var input by remember { mutableStateOf("") }
    var rejectedInput by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var snapshot by remember { mutableStateOf<RemoteZipIndexed?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }
    var pendingFile by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val file = pendingFile ?: return@rememberLauncherForActivityResult
        pendingFile = null
        if (uri?.scheme != "content" || !isActive) {
            file.delete()
            status = "O arquivo não foi salvo."
            return@rememberLauncherForActivityResult
        }
        status = "Salvando o arquivo verificado…"
        val operation = scope.launch(start = CoroutineStart.LAZY) {
            var writing = false
            var saved = false
            try {
                withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    file.inputStream().use { source ->
                        val output = resolver.openOutputStream(uri) ?: throw IOException("Document stream unavailable")
                        writing = true
                        output.use {
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                ensureActive()
                                val size = source.read(buffer)
                                if (size < 0) break
                                it.write(buffer, 0, size)
                            }
                        }
                    }
                    saved = true
                }
                status = "Arquivo verificado e salvo."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = null
                error = "Não foi possível salvar o arquivo."
            } finally {
                val partialLeft = withContext(NonCancellable + Dispatchers.IO) {
                    file.delete()
                    writing && !saved && !runCatching {
                        DocumentsContract.deleteDocument(context.contentResolver, uri)
                    }.getOrDefault(false)
                }
                if (partialLeft) error = "Salvamento interrompido. Pode ter ficado um arquivo incompleto no destino."
                request = null
            }
        }
        request = operation
        operation.start()
    }

    DisposableEffect(Unit) {
        onDispose { pendingFile?.delete() }
    }

    fun start() {
        if (!isActive || request != null) return
        error = null
        status = null
        snapshot = null
        val url = remoteZipUrl(input)
        rejectedInput = url == null
        if (url == null) return
        focus.clearFocus()
        val operation = scope.launch(start = CoroutineStart.LAZY) {
            try {
                snapshot = indexRemoteZipForExport(url)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: RemoteZipException) {
                error = failure.userMessage()
            } catch (_: ArchivePreviewLimit) {
                error = "O índice é grande demais ou usa uma variante não compatível, como ZIP64 ou volumes separados."
            } catch (_: SSLException) {
                error = "Não foi possível validar a conexão HTTPS."
            } catch (_: InterruptedIOException) {
                error = "O servidor demorou para responder. Tente novamente."
            } catch (_: Exception) {
                error = "Não foi possível ler o índice. Confira a conexão e se o link aponta para um ZIP válido."
            } finally {
                request = null
            }
        }
        request = operation
        operation.start()
    }

    fun save(index: Int, indexed: RemoteZipIndexed) {
        val name = indexed.saveName(index) ?: return
        if (!isActive || request != null || pendingFile != null || snapshot !== indexed) return
        error = null
        status = "Lendo e verificando o arquivo selecionado…"
        // The outer owner takes the file before entering IO. A prompt cancellation
        // when withContext returns must still leave a file for finally to remove.
        val operation = scope.launch(start = CoroutineStart.LAZY) {
            var staged: File? = null
            var handedOff = false
            try {
                withContext(Dispatchers.IO) {
                    val dir = File(context.cacheDir, "remote-zip-exports").apply { mkdirs() }
                    val now = System.currentTimeMillis()
                    dir.listFiles { entry -> entry.name.startsWith("entry-") && entry.name.endsWith(".tmp") }
                        ?.forEach { if (now - it.lastModified() > 24 * 60 * 60 * 1000L) it.delete() }
                    val file = File.createTempFile("entry-", ".tmp", dir)
                    staged = file
                    file.outputStream().use { extractRemoteZipMember(indexed, index, it) }
                }
                if (snapshot !== indexed) return@launch
                pendingFile = checkNotNull(staged)
                createDocument.launch(name)
                handedOff = true
                status = "Escolha onde salvar o arquivo verificado."
            } catch (timeout: TimeoutCancellationException) {
                error = "O servidor demorou para entregar o arquivo selecionado."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: RemoteZipException) {
                error = failure.userMessage()
                if (failure.failure == RemoteZipFailure.CHANGED) snapshot = null
            } catch (_: Exception) {
                error = "Não foi possível verificar ou salvar este item do ZIP."
            } finally {
                if (!handedOff) {
                    pendingFile = null
                    withContext(NonCancellable + Dispatchers.IO) { staged?.delete() }
                    status = null
                }
                request = null
            }
        }
        request = operation
        operation.start()
    }

    fun abandon() {
        request?.cancel()
        pendingFile?.delete()
        pendingFile = null
    }
    fun goBack() {
        abandon()
        onBack()
    }

    LaunchedEffect(isActive) { if (!isActive) abandon() }
    BackHandler(enabled = isActive && request != null) { goBack() }
    Column(Modifier.fillMaxSize().imePadding()) {
        VexScreenHeader("Prévia de ZIP remoto", "Consulte o conteúdo antes de baixar", onBack = ::goBack)
        if (request != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "Cole o link HTTPS direto de um ZIP. Consulte o índice ou salve um item compatível sem precisar baixar o ZIP inteiro.",
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            item {
                OutlinedTextField(
                    value = input,
                    onValueChange = {
                        input = it.take(MAX_REMOTE_ZIP_URL_LENGTH + 1)
                        rejectedInput = false
                        error = null
                        snapshot = null
                        status = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = isActive && request == null && pendingFile == null,
                    label = { Text("Link HTTPS direto") },
                    singleLine = true,
                    isError = rejectedInput,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    supportingText = if (rejectedInput) {
                        { Text("Informe um endereço HTTPS sem usuário ou senha.") }
                    } else null,
                )
            }
            item {
                Button(
                    enabled = isActive && request == null && pendingFile == null && input.isNotBlank(),
                    onClick = ::start,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Consultar conteúdo") }
                if (request != null) TextButton(onClick = {
                    status = null
                    error = "Operação cancelada."
                    request?.cancel()
                }) { Text("Cancelar") }
                status?.let { Text(it) }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            snapshot?.let { indexed ->
                val found = indexed.rows
                item {
                    VexSectionLabel(
                        "Conteúdo do arquivo",
                        if (found.isEmpty()) "Nenhum item no índice." else "${found.size} itens no índice.",
                    )
                }
                itemsIndexed(found) { index, row ->
                    VexTonalPanel(verticalSpacing = 4.dp) {
                        Text(row.name, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        val kind = when {
                            row.directory -> "Pasta"
                            row.size >= 0 -> Formatter.formatFileSize(context, row.size)
                            else -> "Tamanho indisponível"
                        }
                        Text(kind + if (row.encrypted) " · Criptografado" else "",
                            style = MaterialTheme.typography.bodySmall)
                        if (indexed.saveName(index) != null) {
                            TextButton(enabled = isActive && request == null && pendingFile == null,
                                onClick = { save(index, indexed) }) { Text("Salvar arquivo") }
                        }
                    }
                }
            }
        }
    }
}

private fun RemoteZipException.userMessage(): String = when (failure) {
    RemoteZipFailure.RANGE_UNSUPPORTED -> "O servidor não respondeu ao pedido de ler apenas parte do arquivo."
    RemoteZipFailure.INVALID_RANGE -> "O servidor retornou uma parte incompleta ou incompatível com a prévia."
    RemoteZipFailure.NO_STRONG_VALIDATOR -> "O servidor não fornece uma identificação estável para conferir o arquivo."
    RemoteZipFailure.CHANGED -> "O arquivo mudou durante a consulta. Tente novamente."
    RemoteZipFailure.REDIRECT -> "O link redireciona para outro endereço. Cole o link final do arquivo."
    RemoteZipFailure.ACCESS_DENIED -> "O servidor recusou o acesso. A prévia não usa cookies ou a sessão do navegador."
    RemoteZipFailure.SERVER -> "O servidor retornou um erro (HTTP $status). Confira o link ou tente novamente."
}
