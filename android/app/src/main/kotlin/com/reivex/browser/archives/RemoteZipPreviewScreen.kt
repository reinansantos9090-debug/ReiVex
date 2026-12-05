package com.reivex.browser.archives

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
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
    var rows by remember { mutableStateOf<List<ArchivePreviewRow>?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }

    fun start() {
        if (!isActive || request != null) return
        error = null
        rows = null
        val url = remoteZipUrl(input)
        rejectedInput = url == null
        if (url == null) return
        focus.clearFocus()
        val operation = scope.launch(start = CoroutineStart.LAZY) {
            try {
                rows = previewRemoteZip(url)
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

    fun goBack() {
        request?.cancel()
        onBack()
    }

    LaunchedEffect(isActive) { if (!isActive) request?.cancel() }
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
                    "Cole o link HTTPS direto do arquivo. A prévia não salva nem extrai arquivos e não adiciona nada à fila.",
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
                        rows = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = isActive && request == null,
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
                    enabled = isActive && request == null && input.isNotBlank(),
                    onClick = ::start,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (request == null) "Consultar conteúdo" else "Consultando…") }
                if (request != null) TextButton(onClick = {
                    error = "Prévia cancelada."
                    request?.cancel()
                }) { Text("Cancelar") }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            rows?.let { found ->
                item {
                    VexSectionLabel(
                        "Conteúdo do arquivo",
                        if (found.isEmpty()) "Nenhum item no índice." else "${found.size} itens no índice.",
                    )
                }
                items(found) { row ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                        Text(row.name, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        val kind = when {
                            row.directory -> "Pasta"
                            row.size >= 0 -> Formatter.formatFileSize(context, row.size)
                            else -> "Tamanho indisponível"
                        }
                        Text(kind + if (row.encrypted) " · Criptografado" else "",
                            style = MaterialTheme.typography.bodySmall)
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
