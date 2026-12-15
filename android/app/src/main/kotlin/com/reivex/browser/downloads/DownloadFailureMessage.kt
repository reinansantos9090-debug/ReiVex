package com.reivex.browser.downloads

import java.io.EOFException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal const val DOWNLOAD_LAST_DNS_STAGE = "lastDnsStage"

internal fun downloadDnsStage(error: Exception): String? = when (error) {
    is DownloadDnsLookupFailure -> if (error.afterRedirect) "AFTER_REDIRECT" else "INITIAL_HOP"
    is UnknownHostException -> "UNDETERMINED"
    else -> null
}

internal fun downloadDnsStageLabel(value: String): String = when (value) {
    "INITIAL_HOP" -> "Primeira conexão"
    "AFTER_REDIRECT" -> "Após redirecionamento"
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
            error is DownloadDnsLookupFailure && error.afterRedirect ->
                "Não foi possível localizar o servidor indicado pelo redirecionamento (DNS)."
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
                "O servidor ainda não aceitou a conexão do arquivo."
            phase==Phase.TRANSFER ->
                "O download foi interrompido durante a transferência."
            else ->
                "Não foi possível concluir esta etapa do download."
        }
        val prefix=if(received==0L) "Ainda não recebi dados. " else ""
        val retry="A nova tentativa é automática."
        val source=if(received==0L && attempts>=3)
            " Se persistir, o link ou a sessão pode ter expirado." else ""
        return prefix+detail+" "+retry+source
    }
}
