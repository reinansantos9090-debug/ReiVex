package com.reivex.browser.downloads

import java.io.EOFException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal const val DOWNLOAD_LAST_DNS_STAGE = "lastDnsStage"

internal fun downloadDnsStage(error: Exception): String? {
    var current: Throwable? = error
    var remaining = 12
    while (current != null && remaining-- > 0) {
        when (current) {
            is DownloadDnsLookupFailure -> return when {
                current.afterRedirect -> "AFTER_REDIRECT"
                current.derivedResource -> "DERIVED_RESOURCE"
                else -> "INITIAL_HOP"
            }
            is UnknownHostException -> return "UNDETERMINED"
        }
        current = current.cause
    }
    return null
}

internal fun downloadDnsStageLabel(value: String): String = when (value) {
    "INITIAL_HOP" -> "Primeira conexão"
    "AFTER_REDIRECT" -> "Após redirecionamento"
    "DERIVED_RESOURCE" -> "Recurso indicado pelo documento"
    "UNDETERMINED" -> "Ponto de falha não identificado"
    else -> "Não informado"
}

internal fun downloadFailureKind(error: Exception): String = when {
    error is DownloadRanges.IncompleteBody -> "IncompleteBody"
    error is UnknownHostException -> "UnknownHostException"
    else -> error.javaClass.simpleName.take(64)
}

/** Honest, non-sensitive connection diagnostics for a queued transfer. */
internal object DownloadFailureMessage {
    enum class Phase { DESTINATION, CONNECTION, TRANSFER, FINISHING }

    /**
     * Cause text that is safe to show on the card: only messages this app
     * itself wrote (they never carry a host, URL or token), otherwise just
     * the exception class name. A generic "interrompido" hid the real HLS
     * failure (empty segment body, invalid MPEG-TS, redirect loop, protocol
     * error) and left the owner and diagnostics in the dark.
     */
    internal fun safeCauseDetail(error: Exception): String {
        var current: Throwable? = error
        var remaining = 12
        while (current != null && remaining-- > 0) {
            val message = current.message?.trim().orEmpty()
            if (message.isNotEmpty() && KNOWN_CAUSE_PREFIXES.any { message.startsWith(it) })
                return message.trimEnd('.') + "."
            current = current.cause
        }
        return "Falha de conexão (${error.javaClass.simpleName.take(64)})."
    }

    private val KNOWN_CAUSE_PREFIXES = listOf(
        "Segmento HLS", "Pacote MPEG-TS", "Campo de adaptação MPEG-TS",
        "Perda ou descontinuidade", "Redirecionamento", "Redirecionamentos",
        "Limite de tentativas HTTP", "Resposta HTTP inválida",
        "Faixa adaptativa incorreta", "Parte adaptativa incompleta",
        "O corpo excedeu a faixa", "O servidor não retornou a faixa HLS",
        "O servidor retornou uma faixa HLS", "Servidor respondeu HTTP",
        "O servidor respondeu sem entregar",
    )

    /** Terminal text for the no-progress cap; both named actions exist on the ERROR card. */
    fun noProgressExhausted(error: Exception): String {
        var current: Throwable? = error
        var remaining = 12
        var dns = false
        while (current != null && remaining-- > 0) {
            if (current is DownloadDestinationBlockedFailure)
                return "Ainda não recebi dados: o destino foi bloqueado por segurança por " +
                    "resolver para rede privada/local (comum com VPN/filtro de DNS). Confira " +
                    "a rede, toque em Retomar ou use Atualizar link no menu."
            if (current is UnknownHostException) dns = true
            current = current.cause
        }
        if (dns) return "Ainda não recebi dados: servidor não localizado (DNS) após várias " +
            "tentativas; o link pode ter expirado. Toque em Retomar ou use Atualizar link no menu."
        return "Ainda não recebi dados após várias tentativas. " + safeCauseDetail(error) +
            " Toque em Retomar ou use Atualizar link no menu."
    }

    /** Terminal text for the deterministic streak cap, cause first. */
    fun deterministicExhausted(error: Exception, received: Long): String =
        safeCauseDetail(error) +
            " As tentativas automáticas pararam para não repetir o mesmo erro." +
            if (received > 0) " As partes já baixadas foram preservadas: toque em Retomar " +
                "para continuar delas, ou use Atualizar link no menu (recomeça do início)."
            else " Toque em Retomar ou use Atualizar link no menu."

    fun storageExhausted(): String =
        "As tentativas automáticas foram pausadas por falta de espaço ou acesso ao armazenamento. Libere espaço ou reautorize a pasta e toque em Retomar; o arquivo parcial foi preservado."

    fun pending(error:Exception,phase:Phase,attempts:Int,received:Long):String {
        val detail=when {
            error is DownloadStorageFailure ->
                "O armazenamento escolhido está indisponível ou sem espaço. Libere espaço ou reconecte a pasta."
            error is DownloadRetryableHttpFailure ->
                "O servidor respondeu HTTP ${error.status}."
            error is DownloadRanges.IncompleteBody ->
                "O servidor encerrou a resposta antes de entregar todos os bytes solicitados. O ReiVex vai conferir os trechos já confirmados antes da nova tentativa."
            phase==Phase.DESTINATION ->
                "O destino não respondeu à gravação. Verifique o espaço e a permissão da pasta."
            error is DownloadDestinationBlockedFailure ->
                "O destino indicado pelo documento foi bloqueado por segurança por resolver para rede privada/local (comum com VPN/filtro de DNS)."
            error is DownloadDnsLookupFailure && error.afterRedirect ->
                "Não foi possível localizar o servidor indicado pelo redirecionamento (DNS)."
            error is DownloadDnsLookupFailure && error.derivedResource ->
                "Não foi possível localizar o servidor do recurso indicado pelo documento (DNS)."
            error is UnknownHostException ->
                "Não foi possível encontrar o servidor (DNS). Se outros downloads funcionam, peça um link novo no aplicativo de origem."
            error is SocketTimeoutException ->
                "O servidor demorou demais para responder."
            error is ConnectException ->
                "O servidor recusou a conexão."
            error is SSLException ->
                "Falha na conexão HTTPS. Verifique data, rede ou certificado."
            error is EOFException ->
                "O servidor encerrou a conexão antes do esperado."
            error is SocketException ->
                "A conexão com o servidor foi interrompida."
            phase==Phase.CONNECTION ->
                "O servidor ainda não aceitou a conexão do arquivo. " + safeCauseDetail(error)
            phase==Phase.TRANSFER -> {
                val cause = safeCauseDetail(error)
                // The card truncates after about two lines: a named
                // segment cause must come first or it is cut off exactly
                // where it identifies the failure.
                if (cause.startsWith("Segmento HLS")) cause
                else "O download foi interrompido durante a transferência. " + cause
            }
            else ->
                "Não foi possível concluir esta etapa do download. " + safeCauseDetail(error)
        }
        val prefix=if(received==0L) "Ainda não recebi dados. " else ""
        val retry="A nova tentativa é automática."
        val source=if(received==0L && attempts>=3 && error !is DownloadDestinationBlockedFailure)
            " Se persistir, o link ou a sessão pode ter expirado." else ""
        return prefix+detail+" "+retry+source
    }
}
