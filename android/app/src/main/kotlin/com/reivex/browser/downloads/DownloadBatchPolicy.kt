package com.reivex.browser.downloads

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException

internal const val DOWNLOAD_BATCH_MAX_LINKS = 50
internal const val DOWNLOAD_BATCH_MAX_TEXT = 96 * 1024
internal const val DOWNLOAD_BATCH_IMPORT_MAX_LINKS = 500
internal const val DOWNLOAD_BATCH_IMPORT_MAX_BYTES = 1024 * 1024
private const val DOWNLOAD_BATCH_MAX_URL = 16_384

// Avoid printing URL paths or query strings if an object is included in diagnostics.
internal class DownloadBatchLink(
    val line: Int, val url: String, val host: String, val category: DownloadCategory = DownloadCategory.OTHER,
) {
    override fun toString(): String = "DownloadBatchLink(line=$line)"
}

internal enum class DownloadBatchIssue { INVALID_LINK, DUPLICATE, URL_TOO_LONG }

internal class DownloadBatchReview(
    val links: List<DownloadBatchLink> = emptyList(),
    val issues: Map<Int, DownloadBatchIssue> = emptyMap(),
    val overLimit: Boolean = false,
)

internal fun DownloadBatchReview.selectedLinks(excludedLines: Set<Int>): List<DownloadBatchLink> =
    links.filterNot { it.line in excludedLines }

/** Only host and the category inferred from the path are searchable; signed queries stay opaque. */
internal fun DownloadBatchReview.visibleLinks(hostSearch: String, category: DownloadCategory?): List<DownloadBatchLink> {
    val query = hostSearch.trim()
    if (query.isEmpty() && category == null) return links
    return links.filter { (category == null || it.category == category) && it.host.contains(query, ignoreCase = true) }
}

/** Toggle the visible subset without changing hidden selections. */
internal fun invertVisibleBatchSelection(
    excludedLines: Set<Int>, visible: List<DownloadBatchLink>,
): Set<Int> {
    if (visible.isEmpty()) return excludedLines
    val result = excludedLines.toMutableSet()
    for (link in visible) if (!result.remove(link.line)) result.add(link.line)
    return result
}

internal fun isValidBatchStart(start: Long, now: Long): Boolean = start == 0L || start > now

internal fun reviewDownloadBatch(input: String): DownloadBatchReview {
    if (input.length > DOWNLOAD_BATCH_MAX_TEXT) return DownloadBatchReview(overLimit = true)
    return reviewBatchRows(input, DOWNLOAD_BATCH_MAX_LINKS, csv = false)
}

internal fun reviewDownloadBatchFile(source: InputStream, csv: Boolean): DownloadBatchReview =
    reviewBatchRows(readDownloadBatchText(source, DOWNLOAD_BATCH_IMPORT_MAX_BYTES),
        DOWNLOAD_BATCH_IMPORT_MAX_LINKS, csv)

private fun reviewBatchRows(input: String, maximum: Int, csv: Boolean): DownloadBatchReview {
    val links = mutableListOf<DownloadBatchLink>()
    val issues = linkedMapOf<Int, DownloadBatchIssue>()
    val seen = hashSetOf<String>()
    var checked = 0
    var firstRow = true
    var linkColumn = 0
    input.removePrefix("\uFEFF").lineSequence().forEachIndexed { index, raw ->
        if (raw.isBlank()) return@forEachIndexed
        val line = index + 1
        // A CSV field spanning physical lines is not supported. Refuse the
        // file rather than interpreting any continuation as a separate URL.
        if (csv && raw.count { it == '"' } % 2 != 0) {
            throw IllegalArgumentException("O CSV contém um campo sem fechamento na linha $line.")
        }
        val columns = if (csv) csvFields(raw) else null
        if (firstRow) {
            firstRow = false
            if (csv && columns != null) {
                val header = columns.indexOfFirst { it.trim().lowercase(java.util.Locale.ROOT) in
                    setOf("url", "link", "address", "endereço", "endereco") }
                if (header >= 0) {
                    linkColumn = header
                    return@forEachIndexed
                }
            }
        }
        // Reject an over-limit batch instead of silently dropping tail entries.
        if (++checked > maximum) return DownloadBatchReview(overLimit = true)
        val url = if (csv) columns?.getOrNull(linkColumn)?.trim() else raw.trim()
        when {
            url.isNullOrEmpty() -> issues[line] = DownloadBatchIssue.INVALID_LINK
            url.length > DOWNLOAD_BATCH_MAX_URL -> issues[line] = DownloadBatchIssue.URL_TOO_LONG
            else -> {
                val parsed = runCatching { DownloadHttp.validateUrl(url) }.getOrNull()
                if (parsed == null) issues[line] = DownloadBatchIssue.INVALID_LINK
                else if (!seen.add(url.substringBefore('#'))) issues[line] = DownloadBatchIssue.DUPLICATE
                else links += DownloadBatchLink(
                    line, url, parsed.host,
                    DownloadCategory.from("", parsed.rawPath.orEmpty().substringAfterLast('/')),
                )
            }
        }
    }
    return DownloadBatchReview(links, issues)
}

/** One link per CSV record. A quoted comma or doubled quote is literal, never a separator. */
private fun csvFields(raw: String): List<String>? {
    val columns = ArrayList<String>()
    val field = StringBuilder()
    var quoted = false
    var closed = false
    var index = 0
    while (index < raw.length) {
        val c = raw[index++]
        when {
            quoted && c == '"' -> {
                if (index < raw.length && raw[index] == '"') {
                    field.append('"')
                    index++
                } else {
                    quoted = false
                    closed = true
                }
            }
            quoted -> field.append(c)
            c == ',' -> {
                if (columns.size >= 63) return null
                columns += field.toString()
                field.setLength(0)
                closed = false
            }
            closed -> if (!c.isWhitespace()) return null
            c == '"' -> {
                if (field.any { !it.isWhitespace() }) return null
                field.setLength(0)
                quoted = true
            }
            else -> field.append(c)
        }
    }
    if (quoted) return null
    columns += field.toString()
    return columns
}

/** Enforces the size while reading; a DocumentsProvider need not report a trustworthy size. */
internal fun readDownloadBatchText(source: InputStream, maximum: Int = DOWNLOAD_BATCH_MAX_TEXT): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = source.read(buffer)
        if (count < 0) break
        if (count == 0) {
            val byte = source.read()
            if (byte < 0) break
            require(output.size() < maximum) { "O arquivo excede o limite." }
            output.write(byte)
        } else {
            require(count <= maximum - output.size()) { "O arquivo excede o limite." }
            output.write(buffer, 0, count)
        }
    }
    val content = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(output.toByteArray()))
        .toString()
    require('\u0000' !in content) { "Escolha um arquivo de texto em UTF-8." }
    return content.removePrefix("\uFEFF")
}

internal data class DownloadBatchReport(
    val accepted: Int,
    val failedLines: List<Int>,
    val schedulingFailure: Boolean,
)

/**
 * Keep a partial success truthful: enqueue can reuse an existing download,
 * and an accepted item is not necessarily a new item or already running.
 */
internal suspend fun submitDownloadBatch(
    links: List<DownloadBatchLink>,
    enqueue: suspend (DownloadBatchLink) -> Unit,
    schedule: suspend () -> Unit,
): DownloadBatchReport {
    var accepted = 0
    val errors = mutableListOf<Int>()
    for (link in links) {
        try {
            enqueue(link)
            accepted++
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            errors += link.line
        }
    }
    var schedulingFailure = false
    if (accepted > 0) {
        try {
            schedule()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            schedulingFailure = true
        }
    }
    return DownloadBatchReport(accepted, errors, schedulingFailure)
}
