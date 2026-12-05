package com.reivex.browser.medialibrary.conversion

/** Validation and export choices that are independent of Android and codecs. */
internal data class ConversionRequest(
    val mode: ConversionMode,
    val startMs: Long,
    val endMs: Long?,
) {
    val removesVideo: Boolean get() = mode == ConversionMode.AUDIO_M4A

    fun validationError(): String? = when {
        startMs < 0L -> "Informe um início de zero segundo ou mais."
        endMs != null && endMs <= startMs -> "O fim precisa ser posterior ao início."
        else -> null
    }
}

internal enum class ConversionMode { MP4, AUDIO_M4A }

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
