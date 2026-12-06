package com.reivex.browser.downloads

/** Presentation evidence from a playlist already parsed by native HLS discovery. */
internal class BrowserHlsPeakBandwidth private constructor(
    val bitsPerSecond: Long?,
    private val page: String,
    private val variantUrl: String,
    private val masterUrl: String,
    private val observedAt: Long,
) {
    fun belongsTo(page: String, variantUrl: String, masterUrl: String): Boolean =
        this.page == page && this.variantUrl == variantUrl && this.masterUrl == masterUrl

    fun freshAt(now: Long): Boolean = now >= observedAt && now - observedAt in 0L..60_000L

    fun withoutDeclaration(): BrowserHlsPeakBandwidth =
        BrowserHlsPeakBandwidth(null, page, variantUrl, masterUrl, observedAt)

    companion object {
        const val MAX_BITS_PER_SECOND = 100_000_000_000L
        private const val TAG = "#EXT-X-STREAM-INF:"
        private val attribute = Regex("""([A-Z0-9-]+)=("[^"\r\n]*"|[^,"\r\n]+)(,|$)""")

        /** Even a missing/invalid declaration is a native receipt; it never extends a past value. */
        fun fromNativeMaster(
            line: String, page: String, variantUrl: String, masterUrl: String, observedAt: Long,
        ): BrowserHlsPeakBandwidth = BrowserHlsPeakBandwidth(
            parseBitsPerSecond(line), page, variantUrl, masterUrl, observedAt,
        )

        private fun parseBitsPerSecond(line: String): Long? {
            if (line.length !in (TAG.length + 1)..4096 || !line.startsWith(TAG)) return null
            var offset = TAG.length
            var declared: Long? = null
            val seen = HashSet<String>()
            while (offset < line.length) {
                val match = attribute.matchAt(line, offset) ?: return null
                val (name, value, separator) = match.destructured
                if (!seen.add(name) || seen.size > 64) return null
                if (name == "BANDWIDTH") {
                    // RFC 8216: BANDWIDTH is the variant's declared peak, not AVERAGE-BANDWIDTH.
                    if (value.length !in 1..12 || value.any { it !in '0'..'9' }) return null
                    declared = value.toLongOrNull()?.takeIf { it in 1L..MAX_BITS_PER_SECOND } ?: return null
                }
                offset = match.range.last + 1
                if (separator == "," && offset == line.length) return null
            }
            return declared
        }
    }
}
