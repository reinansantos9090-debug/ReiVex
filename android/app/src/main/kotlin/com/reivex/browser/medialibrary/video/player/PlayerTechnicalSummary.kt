package com.reivex.browser.medialibrary.video.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import java.util.Locale

internal fun playerTechnicalLine(player: Player): String {
    fun selectedFormat(type: Int): Format? = player.currentTracks.groups
        .filter { it.type == type && it.isSupported }
        .flatMap { group ->
            (0 until group.length)
                .filter { group.isTrackSupported(it) && group.isTrackSelected(it) }
                .map { group.getTrackFormat(it) }
        }
        .firstOrNull()

    fun codecLabel(mime: String?): String? = when (mime?.lowercase(Locale.ROOT)) {
        "video/avc" -> "AVC"
        "video/hevc", "video/h265" -> "HEVC"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/av01" -> "AV1"
        "audio/mp4a-latm" -> "AAC"
        "audio/opus" -> "Opus"
        "audio/vorbis" -> "Vorbis"
        "audio/ac3" -> "AC-3"
        "audio/eac3" -> "E-AC-3"
        "audio/flac" -> "FLAC"
        else -> null
    }

    val video = selectedFormat(C.TRACK_TYPE_VIDEO)
    val audio = selectedFormat(C.TRACK_TYPE_AUDIO)
    val audioLayout = when (audio?.channelCount ?: 0) {
        1 -> "Mono"
        2 -> "Stereo"
        in 3..9 -> "${audio?.channelCount}ch"
        else -> null
    }
    return listOfNotNull(codecLabel(video?.sampleMimeType), audioLayout, codecLabel(audio?.sampleMimeType))
        .joinToString(" • ")
}

internal fun selectedPlayerTrackLabel(player: Player, trackType: Int): String {
    val parameters = player.trackSelectionParameters
    if (trackType == C.TRACK_TYPE_TEXT && trackType in parameters.disabledTrackTypes) return "Off"
    val selectedFormat = player.currentTracks.groups
        .filter { it.type == trackType && it.isSupported }
        .flatMap { group ->
            (0 until group.length)
                .filter { group.isTrackSupported(it) && group.isTrackSelected(it) }
                .map { group.getTrackFormat(it) }
        }
        .firstOrNull()
    return selectedFormat?.label?.takeIf { it.isNotBlank() }
        ?: selectedFormat?.language?.takeIf { it.isNotBlank() }
        ?: if (trackType == C.TRACK_TYPE_TEXT) "Off" else "Automático"
}
