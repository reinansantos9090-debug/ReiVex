package com.reivex.browser.medialibrary.conversion

/** Resolution/bitrate targets for a local MP4 re-encode. */
internal enum class CompressionPreset(
    val label: String,
    val maxHeightPx: Int,
    val defaultBitrateBps: Int,
) {
    SMALL("Pequeno", 480, 600_000),
    BALANCED("Equilibrado", 720, 1_800_000),
    HIGH("Alta qualidade", 1080, 4_000_000),
}

internal data class ConversionRequest(
    val mode: ConversionMode,
    val startMs: Long,
    val endMs: Long?,
    val preset: CompressionPreset = CompressionPreset.BALANCED,
    val videoBitrateBps: Int = preset.defaultBitrateBps,
) {
    val removesVideo: Boolean get() = mode == ConversionMode.AUDIO_M4A
    val requestsVideoReencode: Boolean get() = mode == ConversionMode.MP4
    fun targetHeight(sourceHeightPx: Int): Int =
        minOf(sourceHeightPx, preset.maxHeightPx).coerceAtLeast(1)

    fun validationError(): String? = when {
        mode.lossless && (startMs != 0L || endMs != null) ->
            "A cópia sem perdas usa o arquivo inteiro. Escolha a conversão com recorte para usar um trecho."
        startMs < 0L -> "Informe um início de zero segundo ou mais."
        endMs != null && endMs <= startMs -> "O fim precisa ser posterior ao início."
        mode == ConversionMode.MP4 && videoBitrateBps !in MIN_VIDEO_BITRATE_BPS..MAX_VIDEO_BITRATE_BPS ->
            "Escolha um bitrate de vídeo entre 250 e 8.000 kbps."
        else -> null
    }

    companion object {
        const val MIN_VIDEO_BITRATE_BPS = 250_000
        const val MAX_VIDEO_BITRATE_BPS = 8_000_000
    }
}

internal enum class ConversionMode(
    val label: String, val mime: String, val extension: String, val lossless: Boolean = false,
) {
    MP4("Compactar vídeo em MP4", "video/mp4", "mp4"),
    AUDIO_M4A("Extrair áudio M4A", "audio/mp4", "m4a"),
    COPY_MP4("Copiar faixas para MP4", "video/mp4", "mp4", true),
    COPY_MKV("Copiar faixas para MKV", "video/x-matroska", "mkv", true),
}

internal data class ConversionProgress(val percent: Int, val exporting: Boolean = true) {
    init { require(percent in 0..100) }
}

internal sealed interface ConversionState {
    data object Idle : ConversionState
    data class Running(val progress: ConversionProgress) : ConversionState
    data class Succeeded(val displayName: String) : ConversionState
    data class Failed(val reason: String) : ConversionState
    data object Cancelled : ConversionState
}
