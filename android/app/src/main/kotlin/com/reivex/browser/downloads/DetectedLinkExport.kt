package com.reivex.browser.downloads

import java.net.URI

/** Only metadata needed by a user-reviewed local text/CSV export. */
internal data class DetectedLinkExportCandidate(
    val url: String,
    val format: String = "",
    val quality: String = "",
    val observedCredential: Boolean = false,
)

internal data class DetectedLinkExportPreview(
    val items: List<DetectedLinkExportCandidate>,
    val excludedCount: Int,
    val selectedCount: Int,
) {
    val canExport: Boolean get() = items.isNotEmpty()
}

/** Local-only, explicit-selection export policy for the current normal browser page. */
internal object DetectedLinkExport {
    const val MAX_CANDIDATES = 500
    private const val MAX_URL_LENGTH = 8192
    private const val MAX_LABEL_LENGTH = 80
    private val sensitivePath = Regex("(?i)(?:^|/)(?:token|auth|session|signed|signature|access[_-]?token)(?:/|$)")

    fun preview(
        candidates: List<DetectedLinkExportCandidate>,
        selectedIndices: Set<Int>,
    ): DetectedLinkExportPreview {
        if (selectedIndices.isEmpty()) return DetectedLinkExportPreview(emptyList(), 0, 0)
        val considered = selectedIndices.asSequence()
            .filter { it in candidates.indices && it < MAX_CANDIDATES }
            .sorted()
            .toList()
        val safe = considered.asSequence()
            .map { candidates[it] }
            .filter(::canExport)
            .map { it.copy(format = safeLabel(it.format), quality = safeLabel(it.quality)) }
            .distinctBy { it.url }
            .sortedWith(compareBy<DetectedLinkExportCandidate>({ it.url }, { it.format }, { it.quality }))
            .toList()
        // Each selected candidate omitted from the final distinct output is counted, including duplicates.
        val excluded = selectedIndices.size - safe.size
        return DetectedLinkExportPreview(safe, excluded, selectedIndices.size)
    }

    fun txt(preview: DetectedLinkExportPreview): String =
        preview.items.joinToString(separator = "\n", postfix = if (preview.items.isEmpty()) "" else "\n") { it.url }

    fun csv(preview: DetectedLinkExportPreview): String = buildString {
        append("url,format,quality\r\n")
        preview.items.forEach { item ->
            append(csvCell(item.url)).append(',')
            append(csvCell(item.format)).append(',')
            append(csvCell(item.quality)).append("\r\n")
        }
    }

    fun txtUtf8(preview: DetectedLinkExportPreview): ByteArray = txt(preview).toByteArray(Charsets.UTF_8)
    fun csvUtf8(preview: DetectedLinkExportPreview): ByteArray = csv(preview).toByteArray(Charsets.UTF_8)

    fun canExport(candidate: DetectedLinkExportCandidate): Boolean =
        !candidate.observedCredential && isCredentialFreeHttps(candidate.url)

    private fun isCredentialFreeHttps(raw: String): Boolean {
        if (raw.length !in 8..MAX_URL_LENGTH || raw.any { it.isISOControl() || it.isWhitespace() }) return false
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        return uri.isAbsolute && !uri.isOpaque && uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
            (uri.port == -1 || uri.port in 1..65535) && !sensitivePath.containsMatchIn(uri.path.orEmpty())
    }

    private fun safeLabel(raw: String): String = raw
        .filterNot { it.isISOControl() }
        .take(MAX_LABEL_LENGTH)

    private fun csvCell(raw: String): String {
        val formulaStart = raw.indexOfFirst { !it.isWhitespace() }
        val safe = if (formulaStart >= 0 && raw[formulaStart] in setOf('=', '+', '-', '@')) "'$raw" else raw
        return if (safe.any { it == ',' || it == '"' || it == '\r' || it == '\n' })
            "\"${safe.replace("\"", "\"\"")}\""
        else safe
    }
}
