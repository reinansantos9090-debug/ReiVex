package com.reivex.browser.downloads

import java.math.BigDecimal
import java.util.Locale

/** An allowlisted snapshot, not a serialization of the review or its text inputs. */
internal object BrowserPackageFilterPresetPolicy {
    const val MAX_PRESETS = 8
    const val MAX_NAME = 32
    private val plainName = Regex("[\\p{L}\\p{M}\\p{N} _()\\-]+")
    private val codecs = setOf("avc1", "avc3", "hvc1", "hev1", "av01", "vp08", "vp09", "vp8", "vp9",
        "dvav", "dva1", "dvhe", "dvh1", "mp4a", "ac-3", "ec-3", "ac-4", "opus", "vorbis", "flac", "alac", "mp3")

    private val codecParameter = Regex("[0-9a-flhm]{1,16}")

    private fun supportedCodec(codec: String): Boolean {
        val parts = codec.split('.')
        return parts.first() in codecs && parts.drop(1).all { piece ->
            codecParameter.matches(piece) && piece.any(Char::isDigit)
        }
    }

    fun name(raw: String): String? = raw.trim().takeIf { it.length in 1..MAX_NAME &&
        plainName.matches(it) && it.any(Char::isLetterOrDigit) }

    fun nameKey(name: String): String = name.lowercase(Locale.ROOT)

    data class Settings(
        val type: BrowserMediaPackagePolicy.Filter,
        val size: BrowserMediaPackagePolicy.SizeFilter,
        val source: BrowserCaptureSourceEvidence.Source?,
        val extensions: Set<String>,
        val mime: String?,
        val minimumBytes: Long?,
        val maximumBytes: Long?,
        val minimumDuration: Double?,
        val maximumDuration: Double?,
        val minimumPeak: Long?,
        val maximumPeak: Long?,
        val minimumFps: Int?,
        val maximumFps: Int?,
        val codec: String?,
    ) {
        /** Whole-byte thresholds convert exactly to KB with at most three decimal places. */
        fun sizeText(bytes: Long?) = bytes?.scaled(3).orEmpty()
        fun durationText(seconds: Double?) =
            seconds?.let { BigDecimal.valueOf(it).stripTrailingZeros().toPlainString() }.orEmpty()
        fun peakText(bits: Long?) = bits?.scaled(3).orEmpty()
        fun fpsText(milliFps: Int?) = milliFps?.toLong()?.scaled(3).orEmpty()

        private fun Long.scaled(decimals: Int) =
            BigDecimal.valueOf(this, decimals).stripTrailingZeros().toPlainString()

        fun validated(): Settings? {
            if (extensions.size > 32 || extensions.any { it.length !in 1..16 } ||
                (mime?.length ?: 0) > 79 || (codec?.length ?: 0) > 64 ||
                minimumDuration?.isFinite() == false || maximumDuration?.isFinite() == false
            ) return null
            val parsed = BrowserPackageAdvancedFilters.parse(
                extensions.joinToString(", "), "", false, sizeText(minimumBytes), sizeText(maximumBytes),
                BrowserPackageAdvancedFilters.SizeUnit.KB, mime.orEmpty(), durationText(minimumDuration),
                durationText(maximumDuration), source, peakText(minimumPeak), peakText(maximumPeak),
                fpsText(minimumFps), fpsText(maximumFps), codec.orEmpty(),
            )
            return fromFilters(type, size, parsed)?.takeIf { it == this }
        }
    }

    fun fromFilters(
        type: BrowserMediaPackagePolicy.Filter,
        size: BrowserMediaPackagePolicy.SizeFilter,
        parsed: BrowserPackageAdvancedFilters.Parsed,
    ): Settings? {
        if (parsed.error != null) return null
        val video = parsed.videoDeclarations
        if (video.codec?.let { !supportedCodec(it) } == true) return null
        return Settings(type, size, parsed.source, parsed.extensions, parsed.mime, parsed.minimumBytes,
            parsed.maximumBytes, parsed.minimumDuration, parsed.maximumDuration, parsed.minimumHlsPeak,
            parsed.maximumHlsPeak, video.minimumFps, video.maximumFps, video.codec)
    }

    data class Preset(val name: String, val filters: Settings)
}
