package com.reivex.browser.downloads

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun DownloadRetryHistoryDialog(item: DownloadItem?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val raw = item?.json?.optString(DOWNLOAD_RETRY_HISTORY)
    val entries = remember(item?.id, item?.generation, raw) {
        item?.let { DownloadRetryHistoryPolicy.read(raw, it.generation).asReversed() }.orEmpty()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Histórico de tentativas") },
        text = {
            if (entries.isEmpty()) {
                Text("Nenhuma falha registrada para a transferência atual.")
            } else {
                val formatter = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("As últimas falhas desta transferência, sem endereços nem credenciais.",
                        style = MaterialTheme.typography.bodySmall)
                    for ((_, entry) in entries) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(retryFailureLabel(entry.failure), style = MaterialTheme.typography.titleSmall)
                            Text(formatter.format(Date(entry.occurredAtMs)) + " • " + retryPhaseLabel(entry.phase) +
                                (entry.httpStatus?.let { " • HTTP $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall)
                            entry.measuredBodyBytes?.takeIf { it > 0 }?.let { bytes ->
                                Text("Dados recebidos antes da falha: ${Formatter.formatFileSize(context, bytes)}",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            entry.retryAtMs?.let {
                                Text("Nova tentativa programada para ${formatter.format(Date(it))}",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

private fun retryPhaseLabel(phase: DownloadFailureMessage.Phase): String = when (phase) {
    DownloadFailureMessage.Phase.DESTINATION -> "Destino"
    DownloadFailureMessage.Phase.CONNECTION -> "Conexão"
    DownloadFailureMessage.Phase.TRANSFER -> "Transferência"
    DownloadFailureMessage.Phase.FINISHING -> "Finalização"
}

private fun retryFailureLabel(failure: DownloadRetryHistoryPolicy.Failure): String = when (failure) {
    DownloadRetryHistoryPolicy.Failure.STORAGE -> "Armazenamento indisponível"
    DownloadRetryHistoryPolicy.Failure.HTTP_STATUS -> "Resposta do servidor"
    DownloadRetryHistoryPolicy.Failure.DNS -> "Servidor não encontrado"
    DownloadRetryHistoryPolicy.Failure.TIMEOUT -> "Tempo de espera excedido"
    DownloadRetryHistoryPolicy.Failure.TLS -> "Conexão segura recusada"
    DownloadRetryHistoryPolicy.Failure.CONNECTION -> "Falha na conexão"
    DownloadRetryHistoryPolicy.Failure.EARLY_EOF -> "Transferência interrompida"
    DownloadRetryHistoryPolicy.Failure.INTEGRITY -> "Integridade do arquivo"
    DownloadRetryHistoryPolicy.Failure.SESSION -> "Sessão indisponível"
    DownloadRetryHistoryPolicy.Failure.POLICY -> "Bloqueio de segurança"
    DownloadRetryHistoryPolicy.Failure.OTHER -> "Falha não classificada"
}
