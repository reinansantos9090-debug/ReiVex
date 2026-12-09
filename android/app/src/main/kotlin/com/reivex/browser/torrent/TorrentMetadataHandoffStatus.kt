package com.reivex.browser.torrent

import kotlinx.coroutines.CancellationException
import java.io.IOException

/** Only fixed app messages may cross from local preflight into the handoff. */
internal class TorrentMetadataPreflightFailure(message: String) : IOException(message)

internal class TorrentMetadataLookupFailure(val diagnosis: TorrentMetadataDiagnosis) :
    IOException("Não foi possível obter os metadados do torrent.")

internal suspend fun <T> withTorrentPreviewDiagnosis(
    latency: TorrentMetadataLatency = TorrentMetadataLatency(),
    block: suspend (TorrentMetadataLatency) -> T,
): T {
    return try {
        block(latency)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: TorrentMetadataPreflightFailure) {
        throw failure
    } catch (_: LinkageError) {
        latency.observe(TorrentMetadataSignal.JNI_ERROR)
        throw TorrentMetadataLookupFailure(latency.diagnosis())
    } catch (_: Exception) {
        throw TorrentMetadataLookupFailure(latency.diagnosis())
    }
}

internal fun torrentHandoffLookupMessage(error: Exception): String = when (error) {
    is TorrentMetadataDiscoveryUnavailable, is TorrentMetadataPreflightFailure ->
        error.message ?: "Não foi possível iniciar a busca."
    is TorrentMetadataLookupFailure ->
        "Não foi possível buscar os dados do arquivo. Última etapa observada: ${torrentMetadataStageLabel(error.diagnosis.stage)}."
    else -> "Não foi possível buscar os dados do arquivo. Tente novamente."
}

private fun torrentMetadataStageLabel(stage: TorrentMetadataStage) = when (stage) {
    TorrentMetadataStage.SESSION_SETUP -> "inicialização da sessão"
    TorrentMetadataStage.SOCKET_BINDING -> "abertura de conexões UDP"
    TorrentMetadataStage.DISCOVERY -> "descoberta de pares"
    TorrentMetadataStage.PEER_CONNECTION -> "conexão com pares"
    TorrentMetadataStage.METADATA_EXCHANGE -> "recebimento dos metadados"
    TorrentMetadataStage.METADATA_VALIDATION -> "validação dos metadados"
    TorrentMetadataStage.VERIFIED -> "metadados validados"
    TorrentMetadataStage.NATIVE_ERROR -> "motor nativo"
}

internal fun torrentMetadataTechnicalSummary(report: TorrentMetadataDiagnosis) = buildString {
    append("Diagnóstico: ")
    append(torrentMetadataStageLabel(report.stage))
    report.elapsedMs?.let { append(" ($it ms)") }
    report.timings?.let { time ->
        if (time.cacheHit) append("\nOrigem: cópia local já verificada")
        val checkpoints = listOf(
            "Fila de prévia" to time.previewLockAcquiredMs,
            "Início nativo" to time.nativeStartMs,
            "Sessão pronta" to time.sessionReadyMs,
            "Descoberta" to time.discoveryStartedMs,
            "Primeiro par observado" to time.firstPeerObservedMs,
            "Recebimento" to time.nativeMetadataAlertMs,
            "Validação" to time.verifiedMetadataMs,
            "Início da limpeza" to time.cleanupStartedMs,
            "Conclusão" to time.completedMs,
        ).mapNotNull { (label, ms) -> ms?.let { "$label: $it ms" } }
        if (checkpoints.isNotEmpty()) append(checkpoints.joinToString(separator = "\n", prefix = "\n"))
    }
    // Fixed enum names allow comparing reports without exposing source, peer, or device identifiers.
    if (report.observations.isNotEmpty()) {
        append("\n")
        append(report.observations.sortedBy { it.ordinal }.joinToString { it.name })
    }
}
