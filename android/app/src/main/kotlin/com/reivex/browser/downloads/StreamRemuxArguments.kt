package com.reivex.browser.downloads

/** Explicit demuxers for privately staged bytes. Never auto-open a manifest in FFmpeg. */
internal enum class LocalStreamDemuxer(val argument: String) {
    MP4("mov"), TS("mpegts"), AAC("aac"), AC3("ac3"), EAC3("eac3"), MP3("mp3"), WEBVTT("webvtt"),
}
internal enum class StreamTrackType(val specifier: String, val probeName: String) {
    VIDEO("v", "video"), AUDIO("a", "audio"), SUBTITLE("s", "subtitle"),
}
internal data class StreamMuxInput(
    val path: String,
    val demuxer: LocalStreamDemuxer? = null,
    val required: StreamTrackType? = null,
    val language: String? = null,
    val title: String? = null,
    val defaultTrack: Boolean? = null,
    val requireEmbeddedAudio: Boolean = false,
)

internal object StreamRemuxArguments {
    fun build(
        inputs: List<StreamMuxInput>, output: String, format: StreamOutputFormat,
        trackCounts: List<Map<StreamTrackType, Int>> = emptyList(),
        simpleWebVttOrdinals: Set<Int> = emptySet(),
    ): Array<String> =
        buildList {
            addAll(listOf("-hide_banner", "-loglevel", "error", "-nostdin",
                "-xerror", "-err_detect", "explode", "-abort_on", "empty_output_stream"))
            if (inputs.size > 1) add("-copyts")
            inputs.forEach { input ->
                addAll(listOf("-protocol_whitelist", if (input.path.startsWith("saf:")) "saf,file" else "file",
                    "-format_whitelist", LOCAL_STREAM_FORMATS, "-fflags", "+genpts"))
                input.demuxer?.let { addAll(listOf("-f", it.argument)) }
                addAll(listOf("-i", input.path))
            }
            val typeOrdinals = mutableMapOf<StreamTrackType, Int>()
            inputs.forEachIndexed { index, input ->
                StreamTrackType.entries.forEach { type ->
                    if (index != 0 && type != input.required) return@forEach
                    val specifier = type.specifier
                    val required = type == input.required || type == StreamTrackType.AUDIO && input.requireEmbeddedAudio
                    addAll(listOf("-map", "$index:$specifier" + if (required) "" else "?"))
                }
            }
            inputs.forEachIndexed { index, input ->
                trackCounts.getOrNull(index)?.forEach { (type, count) ->
                    val ordinal = typeOrdinals[type] ?: 0
                    if (type == input.required && count == 1) {
                        val spec = "${type.specifier}:$ordinal"
                        fun safe(value: String?) = value?.filterNot(Char::isISOControl)?.trim()?.take(96)
                            ?.takeIf(String::isNotEmpty)
                        safe(input.language)?.let { language ->
                            val code = runCatching {
                                java.util.Locale.forLanguageTag(language).isO3Language
                            }.getOrDefault("").ifBlank { language }
                            addAll(listOf("-metadata:s:$spec", "language=$code"))
                        }
                        safe(input.title)?.let { addAll(listOf("-metadata:s:$spec", "title=$it")) }
                        input.defaultTrack?.let { addAll(listOf("-disposition:$spec", if (it) "+default" else "-default")) }
                    }
                    typeOrdinals[type] = ordinal + count
                }
            }
            addAll(listOf("-c", "copy"))
            if (format == StreamOutputFormat.MP4)
                simpleWebVttOrdinals.sorted().forEach { addAll(listOf("-c:s:$it", "mov_text")) }
            addAll(listOf("-avoid_negative_ts", "make_zero", "-f", format.muxer, "-y", output))
        }.toTypedArray()
}

// Local media demuxers only. In particular do not follow playlists, external
// concat lists or URLs embedded in a redirect response stored as a file.
internal const val LOCAL_STREAM_FORMATS =
    "mov,mp4,m4a,3gp,3g2,mj2,mpegts,matroska,webm,aac,ac3,eac3,mp3,webvtt,avi,flv,asf,mpeg,ogg,wav,flac"

/** Only plain WebVTT needs no styling/position metadata that mov_text could lose. */
internal fun plainlyTimedWebVtt(text: String): Boolean {
    val lines = text.removePrefix("\uFEFF").lineSequence().map(String::trim).filter(String::isNotEmpty)
        .take(20_001).toList()
    if (lines.size !in 3..20_000 || lines.first() != "WEBVTT") return false
    val cueTime = Regex("""(?:\d{2,}:)?\d{2}:\d{2}\.\d{3}\s+-->\s+(?:\d{2,}:)?\d{2}:\d{2}\.\d{3}""")
    if (lines.drop(1).any { line ->
        line.startsWith("STYLE") || line.startsWith("REGION") || line.startsWith("X-TIMESTAMP-MAP") ||
            '<' in line || '>' in line && !cueTime.matches(line) || "-->" in line && !cueTime.matches(line)
    }) return false
    return lines.any(cueTime::matches)
}
