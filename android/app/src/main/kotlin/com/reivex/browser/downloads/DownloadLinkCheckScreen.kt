package com.reivex.browser.downloads

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import java.io.IOException
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun DownloadLinkCheckScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // A pasted URL may contain a signed query. Its value is not saved to Android's
    // instance state, put in logging/analytics or repeated in a result message.
    var input by remember { mutableStateOf("") }
    var active by remember { mutableStateOf<Job?>(null) }
    var invalid by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<LinkCheckResult?>(null) }

    fun start() {
        if (active != null || input.isBlank()) return
        invalid = false
        error = null
        result = null
        val url = try {
            validateLinkCheckUrl(input)
        } catch (_: IllegalArgumentException) {
            invalid = true
            return
        } catch (_: URISyntaxException) {
            invalid = true
            return
        }
        val operation = scope.launch(start = CoroutineStart.LAZY) {
            try {
                result = checkDownloadLink(url)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IOException) {
                error = linkCheckFailure(failure).description
            } catch (_: IllegalArgumentException) {
                invalid = true
            } finally {
                active = null
            }
        }
        active = operation
        operation.start()
    }

    fun goBack() {
        active?.cancel()
        onBack()
    }
    BackHandler(enabled = active != null) { goBack() }

    Column(Modifier.fillMaxSize().imePadding()) {
        VexScreenHeader("Checar link", "Resposta do servidor, tamanho e retomada", onBack = ::goBack)
        if (active != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Confira um endereço de download de cada vez. O ReiVex consulta apenas os cabeçalhos e não adiciona nada à fila.",
                style = MaterialTheme.typography.bodyLarge)
            OutlinedTextField(
                value = input,
                onValueChange = { text ->
                    input = text.take(16_385)
                    invalid = false
                    error = null
                    result = null
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = active == null,
                label = { Text("Link HTTP ou HTTPS") },
                singleLine = true,
                isError = invalid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                supportingText = if (invalid) {
                    { Text("Informe um único endereço HTTP ou HTTPS, sem usuário, senha ou quebra de linha.") }
                } else null,
            )
            Button(enabled = active == null && input.isNotBlank(), onClick = ::start, modifier = Modifier.fillMaxWidth()) {
                Text(if (active == null) "Checar link" else "Consultando…")
            }
            if (active != null) {
                TextButton(onClick = {
                    error = "Verificação cancelada."
                    active?.cancel()
                }, modifier = Modifier.fillMaxWidth()) { Text("Cancelar verificação") }
            } else if (input.isNotEmpty()) {
                TextButton(onClick = {
                    input = ""
                    invalid = false
                    error = null
                    result = null
                }) { Text("Limpar link") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge) }
            result?.let { value ->
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        VexSectionLabel("Resultado", "Validade apenas para estas respostas do servidor.")
                        LinkCheckDetail("Resposta inicial", "HEAD · HTTP ${value.headStatus}")
                        value.rangeStatus?.let { LinkCheckDetail("Teste de intervalo", "GET Range · HTTP $it") }
                        val size = value.sizeBytes?.let { bytes -> Formatter.formatFileSize(context, bytes) }
                            ?: "O servidor não informou um tamanho verificável."
                        LinkCheckDetail("Tamanho informado", size)
                        LinkCheckDetail("Retomada", value.range.description)
                        value.rangeFailure?.let {
                            Text(it.description, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error)
                        }
                        val explanation = when {
                            value.headStatus in setOf(301, 302, 303, 307, 308) ||
                                value.rangeStatus in setOf(301, 302, 303, 307, 308) ->
                                "O servidor indicou outro endereço. Nenhum redirecionamento foi seguido."
                            value.headStatus == 401 || value.headStatus == 403 ||
                                value.rangeStatus == 401 || value.rangeStatus == 403 ->
                                "O servidor recusou o acesso. A checagem não usa cookies nem a sessão do navegador."
                            value.headStatus == 429 || value.rangeStatus == 429 ->
                                "O servidor limitou as solicitações. Nenhuma nova tentativa automática foi feita."
                            else -> null
                        }
                        explanation?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            Text("O teste não usa cookies nem segue redirecionamentos. Um intervalo aceito não garante que o arquivo permanecerá igual ou que ainda estará disponível na próxima tentativa.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun LinkCheckDetail(label: String, content: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        Text(content, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val LinkCheckRange.description: String
    get() = when (this) {
        LinkCheckRange.VERIFIED -> "O servidor aceitou continuar a partir de um byte após o início (HTTP 206 válido)."
        LinkCheckRange.IGNORED -> "O servidor ignorou o intervalo solicitado neste teste."
        LinkCheckRange.UNVERIFIED -> "A resposta não confirmou a retomada."
        LinkCheckRange.NOT_APPLICABLE -> "A resposta não tem bytes suficientes para testar a retomada."
        LinkCheckRange.NOT_TESTED -> "Não testada para esta resposta."
    }

private val LinkCheckFailure.description: String
    get() = when (this) {
        LinkCheckFailure.TIMEOUT -> "O servidor não respondeu dentro do tempo limite."
        LinkCheckFailure.DNS -> "Não foi possível localizar o servidor."
        LinkCheckFailure.TLS -> "Não foi possível validar a conexão segura com o servidor."
        LinkCheckFailure.NETWORK -> "A conexão falhou antes de concluir a verificação."
    }
