package com.reivex.browser.offline

import android.text.Html
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.text.Normalizer
import java.util.Locale

/**
 * Bounded, local-only text extraction for saved MHTML. It reads only the first text/html MIME
 * document and never resolves links, executes scripts, or opens resources referenced by HTML.
 */
internal object OfflineSearchText {
    const val MAX_ARCHIVE_BYTES = 12L * 1024 * 1024
    const val MAX_TEXT_CHARS = 250_000
    private const val MAX_HTML_BYTES = 2 * 1024 * 1024
    private const val MAX_MIME_PARTS = 128
    private const val MAX_HEADER_CHARS = 16 * 1024
    private val boundaryPattern = Regex("""(?i)boundary\s*=\s*(?:"([^"]{1,200})"|([^;\s]{1,200}))""")
    private val charsetPattern = Regex("""(?i)charset\s*=\s*(?:"([^"]{1,80})"|([^;\s]{1,80}))""")

    fun extract(archive: File): String {
        val length = archive.length()
        if (!archive.isFile || length !in 1..MAX_ARCHIVE_BYTES) return ""
        val bytes = runCatching { archive.inputStream().use { input ->
            val output = ByteArrayOutputStream(length.toInt())
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_ARCHIVE_BYTES) return@use ByteArray(0)
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        } }.getOrDefault(ByteArray(0))
        if (bytes.isEmpty()) return ""
        val mime = String(bytes, Charsets.ISO_8859_1)
        val topHeadersEnd = headerEnd(mime, 0, mime.length) ?: return ""
        if (topHeadersEnd > MAX_HEADER_CHARS) return ""
        val topHeaders = mime.substring(0, topHeadersEnd)
        val boundary = boundaryPattern.find(topHeaders)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
            ?: return ""
        val marker = "--$boundary"
        var partStart = mime.indexOf(marker, topHeadersEnd)
        var parts = 0
        while (partStart >= 0 && parts++ < MAX_MIME_PARTS) {
            val afterMarker = partStart + marker.length
            if (mime.startsWith("--", afterMarker)) break
            val headersEnd = headerEnd(mime, afterMarker, mime.length) ?: break
            if (headersEnd - afterMarker > MAX_HEADER_CHARS) break
            val headers = mime.substring(afterMarker, headersEnd)
            val type = headerValue(headers, "content-type").orEmpty()
            val next = nextBoundary(mime, headersEnd, marker) ?: mime.length
            if (type.substringBefore(';').trim().equals("text/html", ignoreCase = true)) {
                val transfer = headerValue(headers, "content-transfer-encoding").orEmpty().trim().lowercase(Locale.ROOT)
                val encodedLengthLimit = if (transfer in setOf("base64", "quoted-printable")) MAX_HTML_BYTES * 4 else MAX_HTML_BYTES
                if (next - headersEnd > encodedLengthLimit) return ""
                val body = mime.substring(headersEnd, next).trimEnd('\r', '\n')
                val decoded = when (transfer) {
                    "base64" -> runCatching { Base64.decode(body, Base64.DEFAULT) }.getOrNull()
                    "quoted-printable" -> decodeQuotedPrintable(body)
                    "", "7bit", "8bit", "binary" -> body.toByteArray(Charsets.ISO_8859_1)
                    else -> null
                } ?: return ""
                if (decoded.size > MAX_HTML_BYTES) return ""
                val charsetName = charsetPattern.find(type)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                val charset = runCatching { charsetName?.let(Charset::forName) }.getOrNull() ?: Charsets.UTF_8
                val html = runCatching { String(decoded, charset) }.getOrDefault("")
                return visibleText(html)
            }
            partStart = mime.indexOf(marker, next)
        }
        return ""
    }

    /** Accent-, case-, compatibility-, and whitespace-insensitive key used for local matching. */
    fun normalize(value: String): String {
        val decomposed = Normalizer.normalize(value.take(MAX_TEXT_CHARS), Normalizer.Form.NFKD)
        return buildString(decomposed.length) {
            var space = true
            for (char in decomposed) {
                if (Character.getType(char) == Character.NON_SPACING_MARK.toInt() ||
                    Character.getType(char) == Character.COMBINING_SPACING_MARK.toInt() ||
                    Character.getType(char) == Character.ENCLOSING_MARK.toInt()) continue
                if (char.isWhitespace() || char.isISOControl()) {
                    if (!space) append(' ')
                    space = true
                } else {
                    append(char.lowercaseChar())
                    space = false
                }
            }
        }.trim()
    }

    fun matches(text: String, query: String): Boolean {
        val needle = normalize(query)
        return needle.isBlank() || normalize(text).contains(needle)
    }

    private fun visibleText(html: String): String {
        val out = StringBuilder(minOf(html.length, MAX_TEXT_CHARS))
        var i = 0
        var hiddenDepth = 0
        var work = 0
        while (i < html.length && out.length < MAX_TEXT_CHARS && work++ < MAX_HTML_BYTES) {
            if (html[i] == '<') {
                if (html.startsWith("<!--", i)) {
                    val end = html.indexOf("-->", i + 4)
                    i = if (end < 0) html.length else end + 3
                    continue
                }
                val end = html.indexOf('>', i + 1)
                if (end < 0) break
                if (end - i > 4096) { i = end + 1; continue }
                val raw = html.substring(i + 1, end).trim()
                val closing = raw.startsWith("/")
                val name = raw.removePrefix("/").takeWhile { it.isLetterOrDigit() }.lowercase(Locale.ROOT)
                if (name in setOf("script", "style", "head", "noscript", "template", "svg")) {
                    if (closing) hiddenDepth = (hiddenDepth - 1).coerceAtLeast(0) else if (!raw.endsWith("/")) hiddenDepth++
                }
                if (hiddenDepth == 0 && name in setOf("p", "div", "br", "li", "tr", "h1", "h2", "h3", "section", "article")) out.append(' ')
                i = end + 1
                continue
            }
            if (hiddenDepth == 0) out.append(html[i])
            i++
        }
        if (out.isEmpty()) return ""
        return Html.fromHtml(out.toString(), Html.FROM_HTML_MODE_LEGACY).toString()
            .take(MAX_TEXT_CHARS)
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun headerEnd(text: String, from: Int, limit: Int): Int? {
        val crlf = text.indexOf("\r\n\r\n", from)
        val lf = text.indexOf("\n\n", from)
        val end = listOf(crlf, lf).filter { it >= 0 && it < limit }.minOrNull() ?: return null
        return end + if (text.startsWith("\r\n\r\n", end)) 4 else 2
    }

    private fun headerValue(headers: String, name: String): String? {
        val lines = headers.replace("\r\n", "\n").split('\n')
        var currentName = ""
        val value = StringBuilder()
        for (line in lines) {
            if (line.startsWith(" ") || line.startsWith("\t")) {
                if (currentName.equals(name, true)) value.append(' ').append(line.trim())
            } else {
                if (currentName.equals(name, true)) return value.toString().trim()
                val colon = line.indexOf(':')
                currentName = if (colon > 0) line.substring(0, colon).trim() else ""
                value.setLength(0)
                if (currentName.equals(name, true)) value.append(line.substring(colon + 1).trim())
            }
        }
        return value.toString().takeIf { currentName.equals(name, true) }?.trim()
    }

    private fun nextBoundary(text: String, from: Int, marker: String): Int? {
        val crlf = text.indexOf("\r\n$marker", from)
        val lf = text.indexOf("\n$marker", from)
        val result = listOf(crlf, lf).filter { it >= 0 }.minOrNull() ?: return null
        return result + if (text.startsWith("\r\n", result)) 2 else 1
    }

    private fun decodeQuotedPrintable(value: String): ByteArray? {
        val out = ByteArrayOutputStream(minOf(value.length, MAX_HTML_BYTES))
        var i = 0
        while (i < value.length) {
            if (out.size() > MAX_HTML_BYTES) return null
            if (value[i] == '=' && i + 1 < value.length) {
                if (value.startsWith("\r\n", i + 1)) { i += 3; continue }
                if (value.startsWith("\n", i + 1)) { i += 2; continue }
                if (i + 2 >= value.length) return null
                val hi = value[i + 1].digitToIntOrNull(16) ?: return null
                val lo = value[i + 2].digitToIntOrNull(16) ?: return null
                out.write((hi shl 4) or lo)
                i += 3
            } else {
                out.write(value[i].code and 0xff)
                i++
            }
        }
        return out.toByteArray()
    }
}
