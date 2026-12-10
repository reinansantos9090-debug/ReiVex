package com.reivex.browser.downloads

internal enum class DownloadResumeEvidence(val label: String?) {
    UNKNOWN(null),
    ADVERTISED("Retomada: o servidor anuncia suporte, ainda não confirmado."),
    NOT_ADVERTISED("Retomada: o servidor não anuncia suporte a faixas."),
    RANGE_OBSERVED("Retomada: faixa inicial aceita; a continuação ainda depende da identidade do arquivo."),
    RESUME_OBSERVED("Retomada: o servidor aceitou uma faixa não inicial; a identidade do arquivo ainda precisa conferir."),
    RANGE_IGNORED("Retomada: o servidor ignorou a faixa nesta consulta."),
}

/** Infer only from the headers already returned to an authorized metadata request. */
internal fun downloadResumeEvidence(
    method: String, requestedStart: Long?, status: Int, contentRange: String?,
    contentLength: Long, encoding: String?, mime: String?, acceptRanges: String?,
    requestedEnd: Long? = null,
): DownloadResumeEvidence {
    val unknown = DownloadResumeEvidence.UNKNOWN
    if (encoding != null && !encoding.equals("identity", true)) return unknown
    val type = mime.orEmpty().substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
    if (type in setOf("text/html", "application/xhtml+xml", "multipart/byteranges") ||
        type.contains("mpegurl") || type.contains("dash+xml")) return unknown
    if (method == "GET" && requestedStart != null) {
        if (status == 200) return DownloadResumeEvidence.RANGE_IGNORED
        val range = DownloadHttp.range(contentRange) ?: return unknown
        if (status != 206 || range.start != requestedStart ||
            (requestedEnd != null && range.end != requestedEnd) ||
            (contentLength >= 0 && contentLength != range.end - range.start + 1)) return unknown
        return if (range.start > 0) DownloadResumeEvidence.RESUME_OBSERVED else DownloadResumeEvidence.RANGE_OBSERVED
    }
    if (status != 200) return unknown
    return when (acceptRanges?.trim()?.lowercase(java.util.Locale.ROOT)) {
        "bytes" -> DownloadResumeEvidence.ADVERTISED
        "none" -> DownloadResumeEvidence.NOT_ADVERTISED
        else -> unknown
    }
}
