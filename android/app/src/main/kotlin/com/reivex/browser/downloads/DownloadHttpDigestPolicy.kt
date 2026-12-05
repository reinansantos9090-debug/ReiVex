package com.reivex.browser.downloads

import okio.ByteString.Companion.decodeBase64

/** Select a digest for the final identity-encoded file, never for an isolated part. */
internal object DownloadHttpDigestPolicy {
    private const val MAX_FIELD_CHARS = 4096
    private val byteSequence = Regex("""([a-z*][a-z0-9_.*-]*)=:([A-Za-z0-9+/]*={0,2}):""")

    fun select(
        resume: Long,
        status: Int,
        contentRange: String?,
        contentEncoding: String?,
        contentType: String?,
        reprDigest: () -> List<String>,
        contentDigest: () -> List<String>,
        legacy: () -> Pair<String, String>?,
    ): Pair<String, String>? {
        if (resume != 0L || (contentEncoding != null && !contentEncoding.trim().equals("identity", true)) ||
            contentType?.trim()?.startsWith("multipart/", ignoreCase = true) == true) return null
        val complete = when (status) {
            200 -> if (contentRange == null) true else return null
            206 -> {
                val range = DownloadHttp.range(contentRange)?.takeIf { it.start == 0L } ?: return null
                range.end == range.total - 1L
            }
            else -> return null
        }
        sha256(reprDigest())?.let { return it to "SHA-256" }
        if (!complete) return null
        return sha256(contentDigest())?.let { it to "SHA-256" } ?: legacy()
    }

    // Digest Fields defines a dictionary of bytes; support bare SHA-256 members.
    // Ignore ambiguous duplicates and unsupported parameterized dictionaries.
    private fun sha256(fields: List<String>): String? {
        if (fields.isEmpty() || fields.size > 16 || fields.sumOf { it.length.toLong() } > MAX_FIELD_CHARS) return null
        val seen = mutableSetOf<String>()
        var result: String? = null
        for (line in fields) for (member in line.split(',')) {
            val match = byteSequence.matchEntire(member.trim(' ', '\t')) ?: return null
            val (algorithm, encoded) = match.destructured
            if (!seen.add(algorithm)) return null
            if (algorithm != "sha-256") continue
            if (encoded.length != 44 || !encoded.endsWith('=')) return null
            val decoded = encoded.decodeBase64()?.takeIf { it.size == 32 && it.base64() == encoded } ?: return null
            result = decoded.hex()
        }
        return result
    }
}
