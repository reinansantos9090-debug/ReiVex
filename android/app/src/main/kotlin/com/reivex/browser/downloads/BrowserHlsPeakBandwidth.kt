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
        /** Even a missing/invalid declaration is a native receipt; it never extends a past value. */
        fun fromNativeMaster(
            line: String, page: String, variantUrl: String, masterUrl: String, observedAt: Long,
        ): BrowserHlsPeakBandwidth = fromNativeMaster(
            BrowserHlsPresentationAttributes.parseVariantLine(line), page, variantUrl, masterUrl, observedAt,
        )

        fun fromNativeMaster(
            attributes: Map<String, String>?, page: String, variantUrl: String, masterUrl: String, observedAt: Long,
        ): BrowserHlsPeakBandwidth = BrowserHlsPeakBandwidth(
            parseBitsPerSecond(attributes?.get("BANDWIDTH")), page, variantUrl, masterUrl, observedAt,
        )

        private fun parseBitsPerSecond(value: String?): Long? {
            // RFC 8216: BANDWIDTH is the variant's declared peak, not AVERAGE-BANDWIDTH.
            if (value == null || value.length !in 1..12 || value.any { it !in '0'..'9' }) return null
            return value.toLongOrNull()?.takeIf { it in 1L..MAX_BITS_PER_SECOND }
        }
    }
}
