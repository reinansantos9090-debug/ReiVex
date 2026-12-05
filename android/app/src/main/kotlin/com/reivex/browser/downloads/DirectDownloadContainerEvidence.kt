package com.reivex.browser.downloads

/** Identify an unlabeled container only when its header distinguishes the subtype. */
internal object DirectDownloadContainerEvidence {
    data class Format(val extension: String, val mime: String)
    private fun ascii(bytes: ByteArray, offset: Int, count: Int): String =
        if (offset >= 0 && count >= 0 && offset <= bytes.size - count)
            String(bytes, offset, count, Charsets.US_ASCII) else ""
    private fun b(bytes: ByteArray, index: Int) = bytes[index].toInt() and 0xff

    fun specificType(bytes: ByteArray): Format? {
        if (bytes.size < 12) return null
        if (ascii(bytes, 0, 4) == "RIFF" && ascii(bytes, 8, 4) == "AVI ") return Format("avi", "video/x-msvideo")
        if (ascii(bytes, 0, 4) == "OggS") return ogg(bytes)
        if (ascii(bytes, 4, 4) == "ftyp") {
            val boxSize = (0..3).fold(0L) { acc, i -> (acc shl 8) or b(bytes, i).toLong() }
            if (boxSize !in 16L..bytes.size.toLong()) return null
            return when (ascii(bytes, 8, 4)) {
                "M4A ", "M4B " -> Format("m4a", "audio/mp4")
                "M4V " -> Format("m4v", "video/mp4")
                "qt  " -> Format("mov", "video/quicktime")
                "avif", "avis" -> Format("avif", "image/avif")
                "heic", "heix", "hevc", "hevx" -> Format("heic", "image/heic")
                "mif1", "msf1" -> Format("heif", "image/heif")
                // Generic ISO BMFF brands don't distinguish audio, video and images.
                else -> null
            }
        }
        if (listOf(0x1a, 0x45, 0xdf, 0xa3).indices.all { b(bytes, it) == listOf(0x1a, 0x45, 0xdf, 0xa3)[it] }) {
            return when (ebmlDocType(bytes)) {
                "webm" -> Format("webm", "video/webm")
                "matroska" -> Format("mkv", "video/x-matroska")
                else -> null
            }
        }
        return null
    }

    private fun ogg(bytes: ByteArray): Format? {
        if (bytes.size < 28 || b(bytes, 4) != 0 || (b(bytes, 5) and 2) == 0) return null
        val segments = b(bytes, 26)
        val start = 27 + segments
        if (segments == 0 || start >= bytes.size || b(bytes, 27) < 7) return null
        return when {
            b(bytes, 27) >= 8 && ascii(bytes, start, 8) == "OpusHead" -> Format("opus", "audio/opus")
            b(bytes, start) == 1 && ascii(bytes, start + 1, 6) == "vorbis" -> Format("ogg", "audio/ogg")
            b(bytes, start) == 128 && ascii(bytes, start + 1, 6) == "theora" -> Format("ogv", "video/ogg")
            else -> null
        }
    }

    private fun ebmlDocType(bytes: ByteArray): String? {
        fun readVint(at: Int, retainMarker: Boolean): Pair<Int, Int>? {
            if (at >= bytes.size) return null
            val lead = b(bytes, at)
            val count = (1..4).firstOrNull { (lead and (0x80 shr (it - 1))) != 0 } ?: return null
            if (at > bytes.size - count) return null
            val mask = (0x80 shr (count - 1)) - 1
            val value = (1 until count).fold(if (retainMarker) lead else (lead and mask)) { v, off ->
                (v shl 8) or b(bytes, at + off)
            }
            return value to count
        }
        val (headerSize, sizeLength) = readVint(4, false) ?: return null
        var position = 4 + sizeLength
        if (headerSize <= 0 || headerSize > bytes.size - position) return null
        val limit = position + headerSize
        repeat(32) {
            if (position >= limit) return null
            val (id, idLength) = readVint(position, true) ?: return null
            val (size, length) = readVint(position + idLength, false) ?: return null
            val payload = position + idLength + length
            if (payload > limit || size > limit - payload) return null
            if (id == 0x4282) return ascii(bytes, payload, size).takeIf { size in 1..16 }
            position = payload + size
        }
        return null
    }
}
