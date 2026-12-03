package com.reivex.browser.downloads

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException

internal const val DOWNLOAD_BATCH_MAX_LINKS = 50
internal const val DOWNLOAD_BATCH_MAX_TEXT = 96 * 1024
private const val DOWNLOAD_BATCH_MAX_URL = 16_384

// Avoid printing URL paths or query strings if an object is included in diagnostics.
internal class DownloadBatchLink(val line: Int, val url: String, val host: String) {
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

internal fun isValidBatchStart(start: Long, now: Long): Boolean = start == 0L || start > now

internal fun reviewDownloadBatch(input: String): DownloadBatchReview {
    if (input.length > DOWNLOAD_BATCH_MAX_TEXT) return DownloadBatchReview(overLimit = true)
    val links = mutableListOf<DownloadBatchLink>()
    val issues = linkedMapOf<Int, DownloadBatchIssue>()
    val seen = hashSetOf<String>()
    var checked = 0
    input.removePrefix("\uFEFF").lineSequence().forEachIndexed { index, raw ->
        val url = raw.trim()
        if (url.isBlank()) return@forEachIndexed
        // Reject an over-limit batch instead of silently dropping tail entries.
        if (++checked > DOWNLOAD_BATCH_MAX_LINKS) return DownloadBatchReview(overLimit = true)
        val line = index + 1
        when {
            url.length > DOWNLOAD_BATCH_MAX_URL -> issues[line] = DownloadBatchIssue.URL_TOO_LONG
            else -> {
                val parsed = runCatching { DownloadHttp.validateUrl(url) }.getOrNull()
                if (parsed == null) issues[line] = DownloadBatchIssue.INVALID_LINK
                else if (!seen.add(url)) issues[line] = DownloadBatchIssue.DUPLICATE
                else links += DownloadBatchLink(line, url, parsed.host)
            }
        }
    }
    return DownloadBatchReview(links, issues)
}

/** Enforces the size while reading; a DocumentsProvider need not report a trustworthy size. */
internal fun readDownloadBatchText(source: InputStream): String {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(4096)
    while (true) {
        val count = source.read(buffer)
        if (count < 0) break
        if (count == 0) {
            val byte = source.read()
            if (byte < 0) break
            require(output.size() < DOWNLOAD_BATCH_MAX_TEXT) { "O arquivo excede 96 KiB." }
            output.write(byte)
        } else {
            require(count <= DOWNLOAD_BATCH_MAX_TEXT - output.size()) { "O arquivo excede 96 KiB." }
            output.write(buffer, 0, count)
        }
    }
    val content = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(output.toByteArray()))
        .toString()
    require('\u0000' !in content) { "Escolha um arquivo TXT em UTF-8." }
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
