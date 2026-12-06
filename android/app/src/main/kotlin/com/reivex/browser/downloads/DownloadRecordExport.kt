package com.reivex.browser.downloads

import java.util.PriorityQueue

/**
 * Provenance is deliberately opt-in: UNKNOWN never authorizes a URL. VERIFIED_NO_AUTHORIZATION
 * means the caller verified there are no request headers or profile-bound cookie credentials.
 */
internal enum class DownloadExportAuthorization {
    VERIFIED_NO_AUTHORIZATION,
    AUTHENTICATION_PRESENT,
    UNKNOWN,
}

/** Private or unproven source contexts are metadata-only. */
internal enum class DownloadExportSourceContext {
    VERIFIED_NORMAL,
    PRIVATE,
    UNKNOWN,
}

/** Minimal caller-provided values; this policy does not access DownloadStore or decrypt requests. */
internal data class DownloadRecordExportCandidate(
    val filename: String,
    val status: DownloadRecordExportStatus,
    val knownBytes: Long? = null,
    val sourceUrl: String? = null,
    val authorization: DownloadExportAuthorization = DownloadExportAuthorization.UNKNOWN,
    val sourceContext: DownloadExportSourceContext = DownloadExportSourceContext.UNKNOWN,
)

internal enum class DownloadRecordExportStatus(val label: String) {
    QUEUED("Na fila"),
    DOWNLOADING("Baixando"),
    WAITING("Aguardando"),
    VERIFYING("Preparando arquivo"),
    SAVING("Salvando"),
    PAUSED("Pausado"),
    COMPLETE("Concluído"),
    ERROR("Falhou"),
    CORRUPT("Integridade não confere"),
    CANCELLED("Cancelado"),
    UNKNOWN("Desconhecido"),
}

internal data class DownloadRecordExportRow(
    val filename: String,
    val status: String,
    val knownBytes: Long?,
    val url: String?,
)

internal data class DownloadRecordExportPreview(
    val rows: List<DownloadRecordExportRow>,
    val selectedCount: Int,
    val omittedCount: Int,
    val csvBytes: Int,
) {
    val canExport: Boolean get() = rows.isNotEmpty()
}

/** Explicit-selection, local-only CSV formatting and URL eligibility policy for download records. */
internal object DownloadRecordExport {
    const val MAX_ROWS = 1000
    const val MAX_CSV_BYTES = 1024 * 1024
    private const val MAX_FILENAME_CHARS = 512
    private const val CSV_HEADER = "filename,status,bytes,url\r\n"

    /**
     * Only indices explicitly selected by the caller are included. Links require both an explicit
     * link toggle and affirmative authorization/source provenance, then pass DetectedLinkExport's
     * URL checks. Unknown provenance, private sources, or a missing URL export metadata only.
     */
    fun preview(
        candidates: List<DownloadRecordExportCandidate>,
        selectedIndices: Set<Int>,
        includeLinks: Boolean = false,
    ): DownloadRecordExportPreview {
        val headerBytes = CSV_HEADER.toByteArray(Charsets.UTF_8).size
        if (selectedIndices.isEmpty()) return DownloadRecordExportPreview(emptyList(), 0, 0, headerBytes)

        val rows = ArrayList<DownloadRecordExportRow>(minOf(selectedIndices.size, MAX_ROWS))
        var bytesUsed = headerBytes
        // Keep bounded selection memory even if the caller passes a very large/stale index set.
        val selectedHeap = PriorityQueue<Int>(MAX_ROWS + 1, compareByDescending<Int> { it })
        selectedIndices.forEach { index ->
            if (index !in candidates.indices) return@forEach
            if (selectedHeap.size < MAX_ROWS) selectedHeap.add(index)
            else if (index < selectedHeap.peek()) {
                selectedHeap.remove()
                selectedHeap.add(index)
            }
        }
        val selected = selectedHeap.sorted()
        for (index in selected) {
            if (index !in candidates.indices) continue
            val candidate = candidates[index]
            val filename = safeFilename(candidate.filename)
            val url = candidate.sourceUrl
                ?.takeIf { includeLinks && candidate.authorization == DownloadExportAuthorization.VERIFIED_NO_AUTHORIZATION &&
                    candidate.sourceContext == DownloadExportSourceContext.VERIFIED_NORMAL }
                ?.takeIf { DetectedLinkExport.canExport(DetectedLinkExportCandidate(it)) }
            val row = DownloadRecordExportRow(
                filename = filename,
                status = candidate.status.label,
                knownBytes = candidate.knownBytes?.takeIf { it >= 0L },
                url = url,
            )
            val rowCsv = csvRow(row)
            val rowBytes = rowCsv.toByteArray(Charsets.UTF_8).size
            if (bytesUsed + rowBytes > MAX_CSV_BYTES) break
            rows += row
            bytesUsed += rowBytes
        }
        return DownloadRecordExportPreview(
            rows = rows,
            selectedCount = selectedIndices.size,
            omittedCount = (selectedIndices.size - rows.size).coerceAtLeast(0),
            csvBytes = bytesUsed,
        )
    }

    fun csv(preview: DownloadRecordExportPreview): String {
        require(preview.rows.size <= MAX_ROWS) { "CSV exceeds the row limit." }
        val output = StringBuilder(CSV_HEADER)
        var bytesUsed = CSV_HEADER.toByteArray(Charsets.UTF_8).size
        preview.rows.forEach { row ->
            val encodedRow = csvRow(row)
            val rowBytes = encodedRow.toByteArray(Charsets.UTF_8).size
            require(bytesUsed + rowBytes <= MAX_CSV_BYTES) { "CSV exceeds the export size limit." }
            output.append(encodedRow)
            bytesUsed += rowBytes
        }
        require(preview.csvBytes == bytesUsed) { "CSV preview does not match its rows." }
        return output.toString()
    }

    fun csvUtf8(preview: DownloadRecordExportPreview): ByteArray = csv(preview).toByteArray(Charsets.UTF_8)

    internal fun safeFilename(raw: String): String {
        // A display name is not assumed to be a path, but do not export directories
        // or a URL that a provider happened to use as a label.
        if (raw.contains("://", ignoreCase = true)) return "Download"
        return raw.substringAfterLast('/').substringAfterLast('\\')
            .take(MAX_FILENAME_CHARS)
            .filter { it == '\r' || it == '\n' || !it.isISOControl() }
            .ifBlank { "Download" }
    }

    private fun csvRow(row: DownloadRecordExportRow): String = buildString {
        append(csvCell(row.filename)).append(',')
        append(csvCell(row.status)).append(',')
        append(row.knownBytes?.toString().orEmpty()).append(',')
        append(csvCell(row.url.orEmpty())).append("\r\n")
    }

    /** RFC-style quoting plus spreadsheet formula neutralization for every user-controlled cell. */
    private fun csvCell(raw: String): String {
        val formulaStart = raw.indexOfFirst {
            !(it.isWhitespace() || Character.isSpaceChar(it) || Character.isISOControl(it) || it == '\uFEFF')
        }
        val safe = if (formulaStart >= 0 && raw[formulaStart] in setOf('=', '+', '-', '@')) "'$raw" else raw
        return if (safe.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
            "\"${safe.replace("\"", "\"\"")}\""
        } else {
            safe
        }
    }
}
