package com.reivex.browser.downloads

import java.math.BigDecimal
import java.util.Locale

/** Filters the variant's native manifest declaration. These are not playback measurements. */
internal object BrowserPackageVideoDeclarations {
    private val fpsPattern = Regex("[0-9]{1,4}(?:[.,][0-9]{1,3})?")
    private val codecPattern = Regex("[a-z0-9][a-z0-9_-]{0,15}(?:\\.[a-z0-9][a-z0-9_-]{0,15})*")

    data class Filter(
        val minimumFps: Int? = null,
        val maximumFps: Int? = null,
        val codec: String? = null,
        val error: String? = null,
    ) {
        val active get() = minimumFps != null || maximumFps != null || codec != null

        fun accepts(candidate: BrowserMediaPackagePolicy.Candidate): Boolean {
            if (error != null) return false
            if (!active) return true
            val hints = known(candidate) ?: return false
            if (minimumFps != null || maximumFps != null) {
                val fps = hints.maximumFrameRateMilliFps ?: return false
                if (minimumFps != null && fps < minimumFps || maximumFps != null && fps > maximumFps) return false
            }
            if (codec != null && hints.codecIds.none { declared ->
                    val id = declared.lowercase(Locale.ROOT)
                    id == codec || ('.' !in codec && id.substringBefore('.') == codec)
                }) return false
            return true
        }
    }

    fun known(candidate: BrowserMediaPackagePolicy.Candidate): BrowserHlsVariantMetadata.Hints? =
        candidate.hlsVariantMetadata?.takeIf { candidate.format == "hls" }

    fun parse(minimum: String, maximum: String, codec: String): Filter {
        val min = milliFps(minimum)
        val max = milliFps(maximum)
        val code = codec.trim().lowercase(Locale.ROOT).takeIf(String::isNotEmpty)
        val error = when {
            minimum.isNotBlank() && min == null || maximum.isNotBlank() && max == null ->
                "Informe um valor de FPS entre 0 e 1000, com até três casas decimais."
            min != null && max != null && min > max ->
                "O FPS mínimo não pode ser maior que o máximo."
            code != null && (code.length > 64 || !codecPattern.matches(code)) ->
                "Informe um código de codec, como avc1 ou mp4a."
            else -> null
        }
        return Filter(min, max, code, error)
    }

    private fun milliFps(text: String): Int? {
        val value = text.trim()
        if (!fpsPattern.matches(value)) return null
        return runCatching {
            BigDecimal(value.replace(',', '.')).movePointRight(3).intValueExact()
                .takeIf { it in 0..1_000_000 }
        }.getOrNull()
    }
}
