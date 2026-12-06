package com.reivex.browser.downloads

/** Presentation only. Does not retain manifest contents or issue any requests. */
internal enum class BrowserHlsReviewIssue(val preventsStart: Boolean) {
    DECLARED_DRM(true),
    UNSUPPORTED_ENCRYPTION(true),
    INVALID_KEY_DECLARATION(false);

    companion object {
        private const val MAX_MANIFEST_CHARS = 1_048_576
        private const val MAX_KEY_TAG_CHARS = 16_384
        private val attribute = Regex("""([A-Z0-9-]+)=(?:"([^"\r\n]*)"|([^,\s"]+))""")
        private val mediaEncryptionMethods = setOf("AES-128", "SAMPLE-AES", "SAMPLE-AES-CTR", "SAMPLE-AES-CENC")
        // Explicit DRM formats, not vendor substrings or generic encryption.
        private val knownDrmFormats = setOf(
            "com.apple.streamingkeydelivery",
            "com.microsoft.playready",
            "com.widevine",
            "urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed",
        )

        // Accept a finite media playlist only, never a master declaration or a
        // comment. Require a segment after the key state to avoid labelling an
        // orphan declaration after the media as DRM.
        fun fromMediaPlaylist(text: String): BrowserHlsReviewIssue? {
            if (text.length > MAX_MANIFEST_CHARS) return null
            val lines = text.lineSequence().iterator()
            if (!lines.hasNext() || lines.next().trim() != "#EXTM3U") return null
            var pendingSegment = false
            var closed = false
            var keyIssue: BrowserHlsReviewIssue? = null
            var observedIssue: BrowserHlsReviewIssue? = null
            while (lines.hasNext()) {
                val line = lines.next().trim()
                when {
                    line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true) ||
                        line.startsWith("#EXT-X-I-FRAME-STREAM-INF:", ignoreCase = true) ||
                        line.startsWith("#EXT-X-MEDIA:", ignoreCase = true) ||
                        line.startsWith("#EXT-X-SESSION-KEY:", ignoreCase = true) -> return null
                    line == "#EXT-X-ENDLIST" -> closed = true
                    line.startsWith("#EXT-X-KEY:") && !closed -> {
                        val issue = keyDeclaration(line)
                        // Multiple key formats can apply to the same segment.
                        // DownloadHls already rejects any unsupported declaration.
                        keyIssue = if (line == "#EXT-X-KEY:METHOD=NONE") null else strongerIssue(keyIssue, issue)
                    }
                    line.startsWith("#EXTINF:") && !closed -> {
                        pendingSegment = line.substringAfter(':').substringBefore(',')
                            .toDoubleOrNull()?.let { it.isFinite() && it >= 0.0 } == true
                    }
                    line.isNotEmpty() && !line.startsWith('#') && !closed -> {
                        if (pendingSegment) observedIssue = strongerIssue(observedIssue, keyIssue)
                        pendingSegment = false
                    }
                }
            }
            return observedIssue.takeIf { closed }
        }

        // Uncertain declarations outrank a more specific diagnostic so broken
        // attribute syntax isn't presented as proven DRM.
        private fun strongerIssue(a: BrowserHlsReviewIssue?, b: BrowserHlsReviewIssue?) = when {
            a == INVALID_KEY_DECLARATION || b == INVALID_KEY_DECLARATION -> INVALID_KEY_DECLARATION
            a == DECLARED_DRM || b == DECLARED_DRM -> DECLARED_DRM
            else -> a ?: b
        }

        private fun keyDeclaration(line: String): BrowserHlsReviewIssue? {
            if (line.length > MAX_KEY_TAG_CHARS) return INVALID_KEY_DECLARATION
            var offset = "#EXT-X-KEY:".length
            val seen = mutableSetOf<String>()
            var method: String? = null
            var format: String? = null
            var hasUri = false
            while (offset < line.length) {
                val match = attribute.matchAt(line, offset) ?: return INVALID_KEY_DECLARATION
                val name = match.groupValues[1]
                if (!seen.add(name)) return INVALID_KEY_DECLARATION
                when (name) {
                    "METHOD" -> method = match.groups[3]?.value ?: return INVALID_KEY_DECLARATION
                    "KEYFORMAT" -> format = match.groups[2]?.value?.takeIf(String::isNotEmpty)
                        ?: return INVALID_KEY_DECLARATION
                    "URI" -> hasUri = match.groups[2]?.range?.isEmpty() == false
                }
                offset = match.range.last + 1
                if (offset < line.length && (line[offset++] != ',' || offset == line.length)) {
                    return INVALID_KEY_DECLARATION
                }
            }
            return when {
                method == "NONE" ->
                    if (seen.size == 1) null else INVALID_KEY_DECLARATION
                method !in mediaEncryptionMethods || !hasUri -> INVALID_KEY_DECLARATION
                method == "AES-128" && (format == null || format == "identity") -> null
                format in knownDrmFormats -> DECLARED_DRM
                else -> UNSUPPORTED_ENCRYPTION
            }
        }
    }
}

/** A short-lived observation for only one review attempt. The token carries no data. */
internal class BrowserHlsReviewEvidence(
    private val attempt: Any,
    private val observedAt: Long,
    private val issue: BrowserHlsReviewIssue,
) {
    fun issueFor(currentAttempt: Any, elapsedNow: Long): BrowserHlsReviewIssue? =
        issue.takeIf { attempt === currentAttempt && elapsedNow - observedAt in 0 until LIFETIME_MS }

    companion object {
        const val LIFETIME_MS = 30_000L
    }
}
