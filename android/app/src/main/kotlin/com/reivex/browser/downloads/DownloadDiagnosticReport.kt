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
            "DownloadProxyFailure" -> "Falha na rota do proxy"
            "SocketTimeoutException" -> "Tempo limite da conexão"
            "UnknownHostException" -> "Servidor não localizado"
            "DownloadDestinationBlockedFailure" -> "Destino bloqueado por segurança"
            "ConnectException", "SocketException", "IOException" -> "Falha de entrada/saída"
            "SSLHandshakeException", "SSLException", "SSLPeerUnverifiedException" -> "Conexão segura recusada"
            "IncompleteBody" -> "Resposta HTTP incompleta"
            "DownloadRetryableHttpFailure" -> "Resposta HTTP"
            "PermanentFailure" -> "Falha confirmada"
            "RestrictedDownloadRedirect" -> "Redirecionamento recusado"
            else -> "Não classificada"
        }
        val confirmed = row.optLong("bytes", -1L).takeIf { it >= 0L }
        val total = row.optLong("total", -1L).takeIf { it >= 0L && (confirmed == null || it >= confirmed) }
        val retries = row.optInt("attempts", -1).takeIf { it >= 0 }
        return (listOf(
            "ReiVex — diagnóstico de download (v2)",
            "Estado: $state",
            "Etapa: $phase",
            "Categoria da falha: $failure",
            "Último HTTP confirmado: $status",
            "Ponto da falha de DNS: ${downloadDnsStageLabel(row.optString(DOWNLOAD_LAST_DNS_STAGE))}",
            "Tentativas com falha: ${retries ?: "Não informadas"}",
            "Bytes confirmados: ${confirmed ?: "Não informados"}",
            "Total conhecido: ${total ?: "Não informado"}",
        ) + externalEvidence(row)).joinToString("\n", postfix = "\n")
    }

    private fun externalEvidence(row: JSONObject): List<String> {
        val trace = row.optJSONObject(EXTERNAL_TRANSFER_TRACE) ?: return emptyList()
        val stage = when (trace.optString("stage")) {
            "PREPARING" -> "Preparando a transferência"
            "CONNECTING" -> "Abrindo a conexão, sem resposta final"
            "RESPONSE" -> "Resposta HTTP final recebida"
            "BODY_READ" -> "Primeiros bytes lidos"
            "BODY_WRITTEN" -> "Primeiros bytes gravados, sem confirmação de sincronização"
            "BODY_SYNCED" -> "Gravação sincronizada"
            else -> "Não informada"
        }
        val request = when (trace.optString("request")) {
            "GET" -> "GET sem Range"
            "GET_RANGE" -> "GET com Range"
            else -> "Não informada"
        }
        val route = when (trace.optString("transport")) {
            "PROXY" -> "Proxy configurado"
            "OKHTTP" -> "OkHttp"
            "PLATFORM" -> "Cliente do Android"
            else -> "Não informada"
        }
        val status = trace.optInt("status", -1).takeIf { it in 100..599 }?.toString() ?: "Não informado"
        val redirects = trace.optInt("redirects", -1).takeIf { it in 0..99 }?.toString() ?: "Não informados"
        val headerMask = trace.optInt("responseHeaders", -1).takeIf { it in 0..15 }
        val headers = if (status == "Não informado" || headerMask == null) "Não informados" else
            listOf("Content-Type", "Content-Length", "Content-Range", "Content-Disposition")
                .filterIndexed { index, _ -> headerMask and (1 shl index) != 0 }
                .ifEmpty { listOf("Nenhum dos campos analisados") }.joinToString(", ")
        val previewSize = row.optLong("detectedSize", -1L).takeIf { it > 0L }
        val preview = if (previewSize == null) "Não informado" else
            "$previewSize bytes (${if (row.optBoolean("detectedSizeExact")) "informado" else "estimado"})"
        return listOf(
            "Transferência recebida de outro aplicativo",
            "Tamanho detectado antes de baixar: $preview",
            "Última etapa observada: $stage",
            "Forma da requisição: $request",
            "Rota de transferência: $route",
            "Redirecionamentos seguidos: $redirects",
            "Resposta final desta tentativa: $status",
            "Cabeçalhos da resposta (presença): $headers",
        )
    }
}
