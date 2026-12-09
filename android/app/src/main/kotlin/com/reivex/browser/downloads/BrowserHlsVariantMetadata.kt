package com.reivex.browser.downloads

/** Optional master-declared facts; a receipt is made only by native HLS discovery. */
internal class BrowserHlsVariantMetadata private constructor(
    private val scope: Scope,
    private val observedAtMillis: Long,
    private val declared: Hints,
) {
    private data class Scope(
        val page: String,
        val frame: String,
        val exactVariant: String,
        val requestedMaster: String,
    )

    @ConsistentCopyVisibility
    data class Hints internal constructor(
        val maximumFrameRateMilliFps: Int?,
        val codecIds: List<String>,
    ) {
        internal val available: Boolean get() = maximumFrameRateMilliFps != null || codecIds.isNotEmpty()

        internal fun consistentWith(other: Hints) = Hints(
            maximumFrameRateMilliFps.takeIf { it == other.maximumFrameRateMilliFps },
            codecIds.takeIf { it == other.codecIds }.orEmpty(),
        )
    }

    private fun belongsTo(page: String, frame: String, variantUrl: String, masterUrl: String): Boolean =
        scope.page == page && scope.frame == frame && scope.exactVariant == variantUrl &&
            scope.requestedMaster == masterUrl

    private fun freshAt(nowMillis: Long): Boolean = nowMillis >= observedAtMillis &&
        nowMillis - observedAtMillis in 0..PRESENTATION_TTL_MILLIS

    /** Multiple declarations for one exact variant can agree or leave an individual hint unknown. */
    fun withConsistentDeclarations(others: List<BrowserHlsVariantMetadata>): BrowserHlsVariantMetadata {
        val consensus = others.fold(declared) { prior, other ->
            prior.consistentWith(if (other.scope == scope) other.declared else UNKNOWN)
        }
        return BrowserHlsVariantMetadata(scope, observedAtMillis, consensus)
    }

    companion object {
        private const val PRESENTATION_TTL_MILLIS = 60_000L
        private val UNKNOWN = Hints(null, emptyList())

        fun fromNativeMaster(
            attributes: Map<String, String>?, page: String, frame: String, variantUrl: String,
            masterUrl: String, observedAtMillis: Long,
        ): BrowserHlsVariantMetadata = BrowserHlsVariantMetadata(
            Scope(page, frame, variantUrl, masterUrl), observedAtMillis, Hints(
                BrowserHlsPresentationAttributes.maximumFrameRateMilliFps(attributes),
                BrowserHlsPresentationAttributes.codecIds(attributes),
            ),
        )

        /** A later DOM suggestion may retain the receipt but cannot change its age or scope. */
        fun freshestQualified(
            page: String, frame: String, variantUrl: String, masterUrl: String, nowMillis: Long,
            first: BrowserHlsVariantMetadata?, second: BrowserHlsVariantMetadata?,
        ): BrowserHlsVariantMetadata? = listOfNotNull(first, second)
            .filter { it.belongsTo(page, frame, variantUrl, masterUrl) && it.freshAt(nowMillis) }
            .maxByOrNull { it.observedAtMillis }

        /** Use the same-page shelf snapshot, before URL-only merging with visible-player choices. */
        fun captured(page: String, options: List<BrowserMediaOption>, nowMillis: Long): Map<String, Hints> {
            val verified = LinkedHashMap<String, Hints>()
            for (option in options) {
                val receipt = option.hlsVariantMetadata ?: continue
                if (option.format != "hls" || option.page != page || !receipt.freshAt(nowMillis) ||
                    !receipt.belongsTo(option.page, option.frame, option.url, option.masterUrl)) continue
                verified[option.url] = verified[option.url]?.consistentWith(receipt.declared) ?: receipt.declared
            }
            return verified.filterValues { it.available }
        }
    }
}
