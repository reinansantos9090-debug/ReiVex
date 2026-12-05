package com.reivex.browser.downloads

import java.io.InputStream

internal fun InputStream.readNBytesCompat(size: Int): ByteArray {
    val bytes = ByteArray(size)
    var offset = 0
    while (offset < size) {
        val count = read(bytes, offset, size - offset)
        if (count <= 0) break
        offset += count
    }
    return bytes.copyOf(offset)
}

internal fun localStreamDemuxer(bytes: ByteArray, type: StreamTrackType): LocalStreamDemuxer? {
    fun u(index: Int) = bytes.getOrNull(index)?.toInt()?.and(0xff) ?: -1
    fun has(offset: Int, value: String): Boolean =
        offset + value.length <= bytes.size && value.indices.all { u(offset + it) == value[it].code }
    if (bytes.size >= 12 && has(4, "ftyp")) return LocalStreamDemuxer.MP4
    if (type == StreamTrackType.SUBTITLE) {
        val text = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        return if (text.startsWith("WEBVTT") && text.getOrNull(6)?.isWhitespace() == true)
            LocalStreamDemuxer.WEBVTT else null
    }
    if (u(0) == 0x47 && u(188) == 0x47 && u(376) == 0x47) return LocalStreamDemuxer.TS
    if (type != StreamTrackType.AUDIO) return null
    if (u(0) == 0xff && (u(1) and 0xf6) == 0xf0) return LocalStreamDemuxer.AAC
    if (u(0) == 0x0b && u(1) == 0x77 && bytes.size > 5)
        return if (u(5) ushr 3 > 10) LocalStreamDemuxer.EAC3 else LocalStreamDemuxer.AC3
    if (has(0, "ID3")) return LocalStreamDemuxer.MP3
    return null
}
