package com.reivex.browser.downloads

import java.net.URI

internal sealed interface NumberedDownloadResult {
    class Ready(val text: String, val review: DownloadBatchReview) : NumberedDownloadResult
    data class Invalid(val message: String) : NumberedDownloadResult
}

/** Offline generation only: no access to DownloadStore, networking or the scheduler. */
internal object DownloadNumberedTemplate {
    private const val PLACEHOLDER = "{n}"
    private const val MARKER = "reivexnumberedmarker"
    private const val MAX_NUMBER = 999_999_999L
    const val MAX_TEMPLATE_CHARS = 2048

    fun generate(raw: String, start: String, end: String, step: String, padding: String): NumberedDownloadResult {
        val template = raw.trim()
        val badTemplate = NumberedDownloadResult.Invalid(
            "Use um endereço HTTPS com {n} uma única vez no caminho, sem usuário, senha, parâmetros ou fragmento.",
        )
        if (template.length !in 1..MAX_TEMPLATE_CHARS || template.any { it.isWhitespace() || it.isISOControl() } ||
            template.contains(MARKER, ignoreCase = true)) return badTemplate
        val markerIndex = template.indexOf(PLACEHOLDER)
        if (markerIndex < 0 || markerIndex != template.lastIndexOf(PLACEHOLDER)) return badTemplate
        val reference = runCatching { URI(template.replace(PLACEHOLDER, MARKER)) }.getOrNull()
        if (reference == null || !reference.scheme.equals("https", true) || reference.host.isNullOrBlank() ||
            reference.rawUserInfo != null || reference.rawQuery != null || reference.rawFragment != null ||
            reference.port != -1 && reference.port !in 1..65535 ||
            reference.rawPath?.contains(MARKER) != true
        ) return badTemplate

        fun number(value: String) = value.takeIf { it.isNotEmpty() && it.length <= 9 && it.all { c -> c in '0'..'9' } }
            ?.toLongOrNull()?.takeIf { it <= MAX_NUMBER }
        val first = number(start)
        val last = number(end)
        val stride = number(step)
        val width = if (padding.isEmpty()) 0 else number(padding)?.takeIf { it in 0..9 }?.toInt()
        if (first == null || last == null || stride == null || stride <= 0L || first > last || width == null) {
            return NumberedDownloadResult.Invalid(
                "Informe início e fim entre 0 e 999999999, um passo maior que zero e de 0 a 9 dígitos.",
            )
        }
        val count = (last - first) / stride + 1
        if (count > DOWNLOAD_BATCH_MAX_LINKS) {
            return NumberedDownloadResult.Invalid("A sequência gera mais de $DOWNLOAD_BATCH_MAX_LINKS links. Reduza o intervalo.")
        }
        val links = List(count.toInt()) { index ->
            val number = (first + index.toLong() * stride).toString().padStart(width, '0')
            template.replace(PLACEHOLDER, number)
        }.joinToString("\n")
        val review = reviewDownloadBatch(links)
        if (review.overLimit) return NumberedDownloadResult.Invalid("A lista de links gerados excede o limite do lote.")
        if (review.issues.isNotEmpty() || review.links.size != count.toInt()) return badTemplate
        return NumberedDownloadResult.Ready(links, review)
    }
}
