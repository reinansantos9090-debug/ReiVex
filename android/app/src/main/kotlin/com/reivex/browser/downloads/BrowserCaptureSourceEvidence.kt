package com.reivex.browser.downloads

/**
 * Presentation-only evidence from one capture observation. This is not a
 * download permission, a verification of the HTTP response, or server time.
 */
internal class BrowserCaptureSourceEvidence private constructor(
    val source: Source,
    val receivedAt: Long?,
) {
    enum class Source(val portugueseLabel: String) {
        PAGE_LINK("Link da página"),
        PAGE_OR_PLAYER_HINT("Indício da página ou do player"),
        PAGE_REPORTED_RESPONSE("Resposta informada pela página"),
        PLAYLIST_VARIANT("Variante de playlist"),
        UNKNOWN("Origem não identificada"),
    }

    companion object {
        /**
         * [receivedAt] is the supplied option's native monotonic receipt time,
         * when available. A signed value (including zero) can be valid. Never
         * pass page-script time, wall-clock time, or a new timestamp for an
         * older observation. The three synthetic paths describe separate
         * records; conflicting flags are treated as unknown.
         */
        fun fromCapture(
            origin: String?,
            receivedAt: Long?,
            validatedPagedLink: Boolean = false,
            derivedVariant: Boolean = false,
            playerOnly: Boolean = false,
        ): BrowserCaptureSourceEvidence {
            val syntheticSource = when {
                validatedPagedLink && (derivedVariant || playerOnly) -> Source.UNKNOWN
                derivedVariant && playerOnly -> Source.UNKNOWN
                validatedPagedLink -> Source.PAGE_LINK
                derivedVariant -> Source.PLAYLIST_VARIANT
                playerOnly -> Source.PAGE_OR_PLAYER_HINT
                else -> null
            }
            if (syntheticSource != null) return BrowserCaptureSourceEvidence(syntheticSource, null)

            val source = when (origin) {
                "download-link" -> Source.PAGE_LINK
                "visible-video", "source", "quality-link", "source-audio", "subtitle-track" ->
                    Source.PAGE_OR_PLAYER_HINT
                "attachment", "response-media", "response-file", "range-media" ->
                    Source.PAGE_REPORTED_RESPONSE
                "master" -> Source.PLAYLIST_VARIANT
                else -> Source.UNKNOWN
            }
            // Expanding a master creates an option, not an observation of its
            // variant's response. Its option timestamp only ages the shelf.
            val observationTime = when (source) {
                Source.PLAYLIST_VARIANT, Source.UNKNOWN -> null
                else -> receivedAt
            }
            return BrowserCaptureSourceEvidence(source, observationTime)
        }

        /**
         * Propose one intact display record. The caller must group by the
         * exact page and resource URL and use one monotonic clock domain.
         * The first item wins an equal timestamp; without timestamps, prefer
         * the first known source, or the first unknown if no source is known.
         */
        fun mostRecent(
            observations: Iterable<BrowserCaptureSourceEvidence?>,
        ): BrowserCaptureSourceEvidence? {
            var newest: BrowserCaptureSourceEvidence? = null
            var firstKnown: BrowserCaptureSourceEvidence? = null
            var firstUnknown: BrowserCaptureSourceEvidence? = null
            for (observation in observations) {
                observation ?: continue
                val time = observation.receivedAt
                val newestTime = newest?.receivedAt
                if (time != null && (newestTime == null || time > newestTime)) newest = observation
                if (observation.source != Source.UNKNOWN && firstKnown == null) firstKnown = observation
                if (observation.source == Source.UNKNOWN && firstUnknown == null) firstUnknown = observation
            }
            return newest ?: firstKnown ?: firstUnknown
        }
    }
}
