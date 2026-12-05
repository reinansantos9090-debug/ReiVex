package com.reivex.browser.downloads

/**
 * Validates response metadata for one explicitly requested Metalink piece. A null result only
 * permits handing the body to the private staging verifier; it proves neither a piece's hash
 * nor the identity of an origin. Do not use ETags or this check as a substitute for hash checks.
 */
internal object MetalinkPieceResponsePolicy {
    enum class Rejection {
        INVALID_EXPECTATION,
        NOT_PARTIAL_CONTENT,
        INVALID_HEADER_NAME,
        AMBIGUOUS_HEADER,
        CONTENT_RANGE_MISMATCH,
        CONTENT_LENGTH_MISMATCH,
        UNSUPPORTED_CONTENT_ENCODING,
        UNSUPPORTED_TRANSFER_ENCODING,
        CONFLICTING_FRAMING,
        UNSUPPORTED_CONTENT_TYPE,
        UNSUPPORTED_TRAILER,
    }

    /**
     * [headers] contains individual field occurrences, not values picked with getHeaderField
     * or a map of joined values. Omit the status line. Supply headers before representation
     * decompression; the ordinary HTTP client still has to decode/check transfer framing
     * (e.g., chunked) before exact-length and hash verification of the body.
     */
    fun rejection(
        statusCode: Int,
        expectedRange: LongRange,
        expectedTotal: Long,
        headers: Iterable<Pair<String, String>>,
    ): Rejection? {
        val start = expectedRange.first
        val end = expectedRange.last
        if (start < 0 || end < start || end >= expectedTotal) return Rejection.INVALID_EXPECTATION
        // end < expectedTotal <= Long.MAX_VALUE makes this addition safe.
        val expectedLength = end - start + 1
        if (expectedLength > MetalinkPieceTable.MAX_PIECE_BYTES) return Rejection.INVALID_EXPECTATION
        if (statusCode != 206) return Rejection.NOT_PARTIAL_CONTENT

        val relevant = mutableMapOf<String, String>()
        for ((name, raw) in headers) {
            if (name.isEmpty() || !name.all(::isTokenChar)) return Rejection.INVALID_HEADER_NAME
            val key = name.lowercase()
            if (key !in checkedNames) continue
            if (relevant.put(key, raw) != null) return Rejection.AMBIGUOUS_HEADER
        }
        fun field(name: String): String? = relevant[name]?.trim(' ', '\t')

        val range = field("content-range")?.takeIf { it.length <= 65 }
            ?.let(contentRange::matchEntire) ?: return Rejection.CONTENT_RANGE_MISMATCH
        if (decimal(range.groupValues[1]) != start || decimal(range.groupValues[2]) != end ||
            decimal(range.groupValues[3]) != expectedTotal
        ) return Rejection.CONTENT_RANGE_MISMATCH

        val length = field("content-length")
        val transfer = field("transfer-encoding")
        if (length != null && transfer != null) return Rejection.CONFLICTING_FRAMING
        if (length != null && decimal(length) != expectedLength) return Rejection.CONTENT_LENGTH_MISMATCH
        if (transfer != null && !sameToken(transfer, "chunked")) {
            return Rejection.UNSUPPORTED_TRANSFER_ENCODING
        }
        val encoding = field("content-encoding")
        if (encoding != null && !sameToken(encoding, "identity")) {
            return Rejection.UNSUPPORTED_CONTENT_ENCODING
        }
        val type = field("content-type")
        if (type != null && !singleNonMultipartType(type)) return Rejection.UNSUPPORTED_CONTENT_TYPE
        val trailer = field("trailer")
        if (trailer != null && (trailer.length > 1024 || trailer.split(',').any { name ->
                val fieldName = name.trim(' ', '\t')
                fieldName.isEmpty() || !fieldName.all(::isTokenChar) || fieldName.lowercase() in checkedNames
            })
        ) return Rejection.UNSUPPORTED_TRAILER
        return null
    }

    // RFC 9110 Content-Range: exact bytes-unit, one SP, inclusive bounds and known complete length.
    private val contentRange = Regex("[Bb][Yy][Tt][Ee][Ss] ([0-9]{1,19})-([0-9]{1,19})/([0-9]{1,19})")
    private val checkedNames = setOf("content-range", "content-length", "content-encoding",
        "transfer-encoding", "content-type", "trailer")

    private fun decimal(value: String): Long? = value.takeIf {
        it.length in 1..19 && it.all { char -> char in '0'..'9' }
    }?.toLongOrNull()

    /** Only one syntactically valid media type, never a multipart range body. */
    private fun singleNonMultipartType(value: String): Boolean {
        if (value.length !in 1..1024) return false
        var index = 0
        fun token(): String {
            val start = index
            while (index < value.length && isTokenChar(value[index])) index++
            return value.substring(start, index)
        }
        fun consume(char: Char): Boolean {
            if (value.getOrNull(index) != char) return false
            index++
            return true
        }
        fun skipOws() {
            while (value.getOrNull(index) == ' ' || value.getOrNull(index) == '\t') index++
        }
        fun quotedString(): Boolean {
            while (index < value.length) {
                val char = value[index++]
                if (char == '"') return true
                val literal = if (char == '\\') value.getOrNull(index++) ?: return false else char
                if (literal != '\t' && literal !in ' '..'~') return false
            }
            return false
        }

        val type = token()
        if (type.isEmpty() || type == "*" || type.equals("multipart", ignoreCase = true) ||
            !consume('/') || token().let { it.isEmpty() || it == "*" }
        ) return false
        val names = mutableSetOf<String>()
        while (index < value.length) {
            skipOws()
            if (!consume(';')) return false
            skipOws()
            val name = token()
            if (name.isEmpty() || !names.add(name.lowercase()) || !consume('=')) return false
            if (if (consume('"')) !quotedString() else token().isEmpty()) return false
        }
        return true
    }

    private fun sameToken(value: String, expected: String): Boolean =
        value.length == expected.length && value.all(::isTokenChar) && value.equals(expected, ignoreCase = true)

    private fun isTokenChar(char: Char): Boolean =
        char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "!#$%&'*+-.^`_|~"
}
