package com.reivex.browser.downloads

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

/** Preparation for explicit generated-file saves, not a browser capture interface.
 *
 * Only a declared, allowlisted MIME is accepted. This does not inspect signatures, prove that
 * a file is harmless, write a file, or authorize opening it. Callers must save as a document,
 * never render the result in a WebView or infer trust from its extension. Input/output bounds
 * also apply to trusted callers; a future streaming bridge is needed for larger generated files.
 */
internal object GeneratedDataDownloadPolicy {
    const val MAX_DECODED_BYTES = 4 * 1024 * 1024
    const val MAX_HEADER_CHARS = 128
    const val MAX_URI_CHARS = MAX_DECODED_BYTES * 3 + MAX_HEADER_CHARS + 6
    private const val MAX_NAME_CHARS = 160

    data class DecodedFile(val mimeType: String, val fileName: String, val bytes: ByteArray)

    private val extensions = mapOf(
        "image/jpeg" to listOf("jpg", "jpeg"), "image/png" to listOf("png"),
        "image/webp" to listOf("webp"), "image/gif" to listOf("gif"),
        "image/avif" to listOf("avif"), "image/bmp" to listOf("bmp"),
        "audio/mpeg" to listOf("mp3"), "audio/mp4" to listOf("m4a"),
        "audio/aac" to listOf("aac"), "audio/flac" to listOf("flac"),
        "audio/ogg" to listOf("ogg", "oga"), "audio/wav" to listOf("wav"),
        "audio/webm" to listOf("webm"), "audio/opus" to listOf("opus"),
        "video/mp4" to listOf("mp4"), "video/webm" to listOf("webm"),
        "video/x-matroska" to listOf("mkv"), "video/quicktime" to listOf("mov"),
        "video/x-msvideo" to listOf("avi"), "video/mpeg" to listOf("mpeg", "mpg"),
        "text/plain" to listOf("txt"), "application/pdf" to listOf("pdf"),
    )

    /** [explicitSave] must represent a user's save action, not automatic resource discovery.
     * All error messages are constant: data URLs may contain private document contents.
     */
    fun decode(uri: String, suggestedName: String?, explicitSave: Boolean): DecodedFile {
        require(explicitSave) { "Generated files require an explicit save action." }
        require(uri.length <= MAX_URI_CHARS) { "Generated file is too large." }
        require(uri.startsWith("data:", ignoreCase = true)) { "Unsupported generated-file scheme." }
        val comma = uri.indexOf(',', startIndex = 5)
        require(comma in 6..(5 + MAX_HEADER_CHARS)) { "Invalid generated-file header." }
        val parts = uri.substring(5, comma).split(';')
        val mime = parts.first().lowercase(Locale.ROOT)
        require(extensions.containsKey(mime)) { "Unsupported generated-file type." }
        var base64 = false
        var charset: String? = null
        parts.drop(1).forEachIndexed { index, raw ->
            val parameter = raw.lowercase(Locale.ROOT)
            when {
                parameter == "base64" -> {
                    require(!base64 && index == parts.size - 2) { "Invalid generated-file encoding." }
                    base64 = true
                }
                parameter == "charset=utf-8" || parameter == "charset=us-ascii" -> {
                    require(mime == "text/plain" && charset == null && !base64) { "Invalid generated-file charset." }
                    charset = parameter.removePrefix("charset=")
                }
                else -> throw IllegalArgumentException("Unsupported generated-file parameter.")
            }
        }
        val start = comma + 1
        require(start < uri.length) { "Generated file is empty." }
        val bytes = if (base64) decodeBase64(uri, start) else decodePercent(uri, start)
        if (mime == "text/plain") {
            // Binary masquerading as plain text is not accepted. Default to UTF-8, never guess.
            require(bytes.none {
                val byte = it.toInt() and 255
                byte == 127 || (byte < 32 && byte != 9 && byte != 10 && byte != 13)
            }) {
                "Invalid generated text."
            }
            if (charset == "us-ascii") require(bytes.all { it >= 0 }) { "Invalid generated text." }
            try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes))
            } catch (_: java.nio.charset.CharacterCodingException) {
                throw IllegalArgumentException("Invalid generated text.")
            }
        }
        return DecodedFile(mime, safeName(suggestedName, extensions.getValue(mime)), bytes)
    }

    private fun decodeBase64(value: String, start: Int): ByteArray {
        val length = value.length - start
        require(length % 4 == 0) { "Invalid generated-file base64." }
        val padding = if (value.endsWith("==")) 2 else if (value.endsWith('=')) 1 else 0
        val size = length.toLong() / 4 * 3 - padding
        require(size in 1..MAX_DECODED_BYTES.toLong()) { "Generated file is too large." }
        val contentEnd = value.length - padding
        // Validate the entire payload before allocation, including non-canonical trailing bits.
        for (i in start until contentEnd) require(sextet(value[i]) >= 0) { "Invalid generated-file base64." }
        for (i in contentEnd until value.length) require(value[i] == '=') { "Invalid generated-file base64." }
        require(padding != 2 || sextet(value[contentEnd - 1]) and 15 == 0) { "Invalid generated-file base64." }
        require(padding != 1 || sextet(value[contentEnd - 1]) and 3 == 0) { "Invalid generated-file base64." }
        val bytes = ByteArray(size.toInt())
        var out = 0
        var offset = start
        while (offset < value.length) {
            val a = sextet(value[offset++])
            val b = sextet(value[offset++])
            val c = sextet(value[offset++]).coerceAtLeast(0)
            val d = sextet(value[offset++]).coerceAtLeast(0)
            bytes[out++] = ((a shl 2) or (b shr 4)).toByte()
            if (out < bytes.size) bytes[out++] = ((b shl 4) or (c shr 2)).toByte()
            if (out < bytes.size) bytes[out++] = ((c shl 6) or d).toByte()
        }
        return bytes
    }

    private fun sextet(c: Char): Int = when (c) {
        in 'A'..'Z' -> c - 'A'
        in 'a'..'z' -> c - 'a' + 26
        in '0'..'9' -> c - '0' + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }

    private fun decodePercent(value: String, start: Int): ByteArray {
        // A counting pass avoids a second payload-sized buffer and rejects over-limit output
        // before allocation. '+' is literal data, not form-urlencoded space.
        var size = 0
        var offset = start
        while (offset < value.length) {
            val c = value[offset]
            if (c == '%') {
                require(offset + 2 < value.length && hex(value[offset + 1]) >= 0 && hex(value[offset + 2]) >= 0) {
                    "Invalid generated-file percent encoding."
                }
                offset += 3
            } else {
                require(c.code in 33..126 && c != '#' && c != '"' && c != '<' && c != '>' && c != '\\') {
                    "Invalid generated-file character."
                }
                offset++
            }
            size++
            require(size <= MAX_DECODED_BYTES) { "Generated file is too large." }
        }
        val bytes = ByteArray(size)
        offset = start
        for (i in bytes.indices) {
            bytes[i] = if (value[offset] == '%') {
                ((hex(value[offset + 1]) shl 4) or hex(value[offset + 2])).toByte().also { offset += 3 }
            } else value[offset++].code.toByte()
        }
        return bytes
    }

    private fun hex(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'A'..'F' -> c - 'A' + 10
        in 'a'..'f' -> c - 'a' + 10
        else -> -1
    }

    private fun safeName(suggested: String?, allowedExtensions: List<String>): String {
        // Never let a name turn a document save into a path, active content, or an executable.
        val clean = suggested.orEmpty().take(1024).map { c ->
            if (c.isLetterOrDigit() || c in " ._-()") c else '_'
        }.joinToString("").trim(' ', '.')
        val suffix = clean.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val extension = suffix.takeIf { it in allowedExtensions } ?: allowedExtensions.first()
        val stem = (if ('.' in clean) clean.substringBeforeLast('.') else clean)
            .trim(' ', '.').take(MAX_NAME_CHARS - extension.length - 1).ifBlank { "download" }
        return "$stem.$extension"
    }
}
