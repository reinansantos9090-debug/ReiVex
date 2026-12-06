package com.reivex.browser.downloads

import org.json.JSONObject

/** Stable allowlist for a shareable report. Never open the encrypted request record. */
internal object DownloadDiagnosticReport {
    fun render(row: JSONObject): String {
        val state = when (row.optString("state")) {
            "ERROR" -> "Falhou"
            "WAITING" -> "Aguardando nova tentativa"
            "PAUSED" -> "Pausado"
            "CORRUPT" -> "Integridade não conferiu"
            "QUEUED" -> "Na fila"
            "DOWNLOADING" -> "Transferindo"
            "VERIFYING", "SAVING" -> "Finalizando"
            "COMPLETE" -> "Concluído"
            "CANCELLED" -> "Cancelado"
            else -> "Não informado"
        }
        val phase = when (row.optString("lastFailurePhase")) {
            "DESTINATION" -> "Preparação do destino"
            "CONNECTION" -> "Conexão"
            "TRANSFER" -> "Transferência"
            "FINISHING" -> "Finalização"
            else -> "Não informada"
        }
        val status = row.optInt("lastHttpStatus", -1).takeIf { it in 100..599 }?.toString() ?: "Não informado"
        val failure = when (row.optString("lastFailureKind")) {
            "DownloadStorageFailure", "DownloadInsufficientSpace" -> "Armazenamento"
            "SecurityException" -> "Permissão ou segurança"
            "DownloadSessionUnavailableException" -> "Sessão indisponível"
            "SocketTimeoutException" -> "Tempo limite da conexão"
            "UnknownHostException" -> "Servidor não localizado"
            "ConnectException", "SocketException", "IOException" -> "Falha de entrada/saída"
            "SSLHandshakeException", "SSLException", "SSLPeerUnverifiedException" -> "Conexão segura recusada"
            "DownloadRetryableHttpFailure" -> "Resposta HTTP"
            "PermanentFailure" -> "Falha confirmada"
            "RestrictedDownloadRedirect" -> "Redirecionamento recusado"
            else -> "Não classificada"
        }
        val confirmed = row.optLong("bytes", -1L).takeIf { it >= 0L }
        val total = row.optLong("total", -1L).takeIf { it >= 0L && (confirmed == null || it >= confirmed) }
        val retries = row.optInt("attempts", -1).takeIf { it >= 0 }
        val generation = when (val value = row.opt("generation")) {
            is Int -> value.toLong()
            is Long -> value
            else -> -1L
        }
        val recent = DownloadRetryHistoryPolicy.read(row.opt(DOWNLOAD_RETRY_HISTORY) as? String, generation)
        val summary = listOf(
            "ReiVex — diagnóstico de download (v2)",
            "Estado: $state",
            "Etapa: $phase",
            "Categoria da falha: $failure",
            "Último HTTP confirmado: $status",
            "Tentativas com falha: ${retries ?: "Não informadas"}",
            "Bytes confirmados: ${confirmed ?: "Não informados"}",
            "Total conhecido: ${total ?: "Não informado"}",
        )
        val history = if (recent.isEmpty()) {
            listOf("Falhas recentes nesta transferência: sem registros.")
        } else {
            listOf("Falhas recentes nesta transferência (da mais antiga à mais recente):") +
                recent.map { (_, event) ->
                    val http = event.httpStatus?.let { " · HTTP $it" }.orEmpty()
                    val retry = if (event.retryAtMs != null) " · retentativa automática programada" else ""
                    "- ${historyPhase(event.phase)} · ${historyFailure(event.failure)}$http$retry"
                }
        }
        return (summary + "" + history).joinToString("\n", postfix = "\n")
    }

    private fun historyPhase(phase: DownloadFailureMessage.Phase): String = when (phase) {
        DownloadFailureMessage.Phase.DESTINATION -> "Preparação do destino"
        DownloadFailureMessage.Phase.CONNECTION -> "Conexão"
        DownloadFailureMessage.Phase.TRANSFER -> "Transferência"
        DownloadFailureMessage.Phase.FINISHING -> "Finalização"
    }

    private fun historyFailure(failure: DownloadRetryHistoryPolicy.Failure): String = when (failure) {
        DownloadRetryHistoryPolicy.Failure.STORAGE -> "Armazenamento indisponível"
        DownloadRetryHistoryPolicy.Failure.HTTP_STATUS -> "Resposta HTTP"
        DownloadRetryHistoryPolicy.Failure.DNS -> "Servidor não localizado"
        DownloadRetryHistoryPolicy.Failure.TIMEOUT -> "Tempo limite excedido"
        DownloadRetryHistoryPolicy.Failure.TLS -> "Conexão segura recusada"
        DownloadRetryHistoryPolicy.Failure.CONNECTION -> "Falha na conexão"
        DownloadRetryHistoryPolicy.Failure.EARLY_EOF -> "Transferência interrompida"
        DownloadRetryHistoryPolicy.Failure.INTEGRITY -> "Integridade do arquivo"
        DownloadRetryHistoryPolicy.Failure.SESSION -> "Sessão indisponível"
        DownloadRetryHistoryPolicy.Failure.POLICY -> "Bloqueio de segurança"
        DownloadRetryHistoryPolicy.Failure.OTHER -> "Falha não classificada"
    }
}
