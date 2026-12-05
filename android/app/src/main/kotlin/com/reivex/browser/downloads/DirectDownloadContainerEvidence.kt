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
                "M4A " -> Format("m4a", "audio/mp4")
                "M4B " -> Format("m4b", "audio/mp4")
                "M4V " -> Format("m4v", "video/mp4")
                "qt  " -> Format("mov", "video/quicktime")
                "avif", "avis" -> Format("avif", "image/avif")
                "heic", "heix", "hevc", "hevx" -> Format("heic", "image/heic")
                "mif1", "msf1" -> Format("heif", "image/heif")
                // Generic ISO BMFF brands don't distinguish audio, video and images.
                else -> null
            }
        }
        if (b(bytes, 0) == 0x1a && b(bytes, 1) == 0x45 && b(bytes, 2) == 0xdf && b(bytes, 3) == 0xa3)
            return ebmlMedia(bytes)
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

    private fun ebmlMedia(bytes: ByteArray): Format? {
        data class Element(val id: Long, val payload: Int, val end: Int, val complete: Boolean)

        fun readVint(at: Int, retainMarker: Boolean): Pair<Long, Int>? {
            if (at >= bytes.size) return null
            val lead = b(bytes, at)
            val count = (1..if (retainMarker) 4 else 8).firstOrNull { (lead and (0x80 shr (it - 1))) != 0 } ?: return null
            if (at > bytes.size - count) return null
            val mask = (0x80 shr (count - 1)) - 1
            val value = (1 until count).fold((if (retainMarker) lead else (lead and mask)).toLong()) { v, off ->
                (v shl 8) or b(bytes, at + off).toLong()
            }
            return value to count
        }
        fun element(at: Int, limit: Int): Element? {
            if (at >= limit) return null
            val (id, idLength) = readVint(at, true) ?: return null
            val (size, sizeLength) = readVint(at + idLength, false) ?: return null
            val payload = at + idLength + sizeLength
            if (payload > limit) return null
            val complete = size <= limit - payload
            return Element(id, payload, if (complete) payload + size.toInt() else limit, complete)
        }
        fun children(start: Int, limit: Int): Sequence<Element> = sequence {
            var at = start
            repeat(64) {
                val e = element(at, limit) ?: return@sequence
                yield(e)
                if (!e.complete || e.end <= at) return@sequence
                at = e.end
            }
        }
        val header = element(0, bytes.size)?.takeIf { it.id == 0x1a45dfa3L && it.complete } ?: return null
        val doctype = children(header.payload, header.end).firstOrNull {
            it.id == 0x4282L && it.complete && it.end - it.payload in 1..16
        }?.let { ascii(bytes, it.payload, it.end - it.payload) } ?: return null
        if (doctype !in setOf("webm", "matroska")) return null
        val segment = children(header.end, bytes.size).firstOrNull { it.id == 0x18538067L } ?: return null
        val tracks = children(segment.payload, segment.end).firstOrNull { it.id == 0x1654ae6bL && it.complete } ?: return null
        val types = children(tracks.payload, tracks.end).filter { it.id == 0xaeL && it.complete }.mapNotNull { entry ->
            children(entry.payload, entry.end).firstOrNull { it.id == 0x83L && it.complete && it.end == it.payload + 1 }
                ?.let { b(bytes, it.payload) }
        }.toSet()
        return when {
            1 in types -> if (doctype == "webm") Format("webm", "video/webm") else Format("mkv", "video/x-matroska")
            2 in types -> if (doctype == "webm") Format("webm", "audio/webm") else Format("mka", "audio/x-matroska")
            else -> null
        }
    }
}
