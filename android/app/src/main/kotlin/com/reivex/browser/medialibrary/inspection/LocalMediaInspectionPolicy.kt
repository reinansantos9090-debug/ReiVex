package com.reivex.browser.medialibrary.inspection

/** Pure bounds and normalization for values reported by Android media extractors. */
internal object LocalMediaInspectionPolicy {
    const val MAX_TRACKS = 32
    const val MAX_MIME_LENGTH = 128
    const val MAX_DIMENSION = 100_000
    const val MAX_DURATION_MS = 31_536_000_000L
    const val MAX_CHANNELS = 1024
    const val MAX_SAMPLE_RATE_HZ = 768_000
    const val MAX_BITRATE_BPS = 1_000_000_000

    data class Track(
        val index: Int,
        val mime: String,
        val width: Int? = null,
        val height: Int? = null,
        val durationMs: Long? = null,
        val channels: Int? = null,
        val sampleRateHz: Int? = null,
        val bitrateBps: Int? = null,
    )

    fun mime(raw: String?): String? = raw?.takeIf {
        it.length in 1..MAX_MIME_LENGTH && it == it.trim() && MIME_PATTERN.matches(it)
    }

    fun isLocalDocumentUri(
        scheme: String?,
        authority: String?,
        hasQuery: Boolean,
        hasFragment: Boolean,
        isDocumentUri: Boolean,
    ): Boolean = scheme == "content" && !hasQuery && !hasFragment && isDocumentUri &&
        authority in LOCAL_DOCUMENT_AUTHORITIES

    fun track(
        index: Int,
        rawMime: String?,
        width: Int?,
        height: Int?,
        durationUs: Long?,
        channels: Int?,
        sampleRateHz: Int?,
        bitrateBps: Int?,
    ): Track? {
        if (index < 0) return null
        val mime = mime(rawMime) ?: return null
        val type = mime.substringBefore('/').lowercase()
        if (type != "audio" && type != "video") return null
        val isVideo = type == "video"
        val resolution = if (isVideo && width.inRange(1, MAX_DIMENSION) && height.inRange(1, MAX_DIMENSION)) width to height else null
        val durationMs = durationUs?.takeIf { it > 0L }?.div(1_000L)?.takeIf { it in 1L..MAX_DURATION_MS }
        return Track(
            index = index,
            mime = mime,
            width = resolution?.first,
            height = resolution?.second,
            durationMs = durationMs,
            channels = channels.takeIf { !isVideo && it.inRange(1, MAX_CHANNELS) },
            sampleRateHz = sampleRateHz.takeIf { !isVideo && it.inRange(1, MAX_SAMPLE_RATE_HZ) },
            bitrateBps = bitrateBps.takeIf { it.inRange(1, MAX_BITRATE_BPS) },
        )
    }

    fun boundedTracks(tracks: List<Track>): List<Track> = tracks.take(MAX_TRACKS)

    fun durationMs(retrieverDurationMs: Long?, tracks: List<Track>): Long? =
        retrieverDurationMs?.takeIf { it in 1L..MAX_DURATION_MS }
            ?: tracks.mapNotNull(Track::durationMs).filter { it in 1L..MAX_DURATION_MS }.maxOrNull()

    private fun Int?.inRange(min: Int, max: Int): Boolean = this != null && this in min..max
    private val MIME_PATTERN = Regex("[A-Za-z0-9!_.+-]+/[A-Za-z0-9!_.+-]+")
    private val LOCAL_DOCUMENT_AUTHORITIES = setOf(
        "com.android.externalstorage.documents",
        "com.android.providers.downloads.documents",
        "com.android.providers.media.documents",
    )
}
