package com.reivex.browser.downloads

/** Structural gate for containers that can be parsed from already committed leading bytes. */
internal object ProgressiveContainerDetector {
    const val MAX_INDEX_BYTES = 16 * 1024 * 1024
    private const val TS_PACKET_BYTES = 188

    fun inspect(prefix: ByteArray, totalBytes: Long?): ProgressiveMediaAssessment {
        if (isAdaptiveManifest(prefix))
            return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.ADAPTIVE_MANIFEST)
        val transportSyncOffset = when {
            prefix.firstOrNull() == 0x47.toByte() -> 0
            prefix.getOrNull(4) == 0x47.toByte() -> 4
            else -> null
        }
        if (transportSyncOffset != null) {
            val requiredSize = transportSyncOffset + TS_PACKET_BYTES * 4
            if (prefix.size < requiredSize)
                return ProgressiveMediaAssessment.WaitingForIndex(prefix.size.toLong())
            if (looksLikeTransportStream(prefix, transportSyncOffset))
                return ProgressiveMediaAssessment.Ready(ProgressiveMediaKind.MPEG_TRANSPORT_STREAM)
        }
        if (prefix.size >= 4 && prefix.copyOfRange(0, 4).contentEquals(EBML_HEADER))
            return inspectMatroskaHeader(prefix, totalBytes)
        if (prefix.size < 8) return ProgressiveMediaAssessment.WaitingForIndex(prefix.size.toLong())

        if (!isType(prefix, 4, "ftyp"))
            return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED)

        var cursor = 0
        var sawFtyp = false
        var sawMediaData = false
        var boxes = 0
        while (cursor < prefix.size && boxes++ < 4096) {
            if (prefix.size - cursor < 8)
                return ProgressiveMediaAssessment.WaitingForIndex(cursor.toLong())
            val shortSize = uint32(prefix, cursor)
            val type = asciiType(prefix, cursor + 4)
            val headerSize: Int
            val boxSize: Long
            when (shortSize) {
                0L -> return if (type == "mdat")
                    ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.INDEX_NOT_AT_START)
                else ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED)
                1L -> {
                    if (prefix.size - cursor < 16)
                        return ProgressiveMediaAssessment.WaitingForIndex(cursor.toLong())
                    headerSize = 16
                    boxSize = uint64(prefix, cursor + 8)
                }
                else -> {
                    headerSize = 8
                    boxSize = shortSize
                }
            }
            if (boxSize < headerSize.toLong() || boxSize > Long.MAX_VALUE - cursor)
                return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED)
            if (type == "ftyp") sawFtyp = true
            if (type == "moov") {
                if (!sawFtyp || sawMediaData)
                    return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.INDEX_NOT_AT_START)
                if (boxSize > MAX_INDEX_BYTES)
                    return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.INDEX_TOO_LARGE)
                val end = cursor.toLong() + boxSize
                if (end > prefix.size)
                    return ProgressiveMediaAssessment.WaitingForIndex(cursor.toLong())
                return ProgressiveMediaAssessment.Ready(ProgressiveMediaKind.ISO_BMFF_FAST_START)
            }
            if (type == "mdat") sawMediaData = true
            if (boxSize > MAX_INDEX_BYTES && type in setOf("ftyp", "moov"))
                return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.INDEX_TOO_LARGE)
            val next = cursor.toLong() + boxSize
            if (next > MAX_INDEX_BYTES && type != "mdat")
                return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.INDEX_TOO_LARGE)
            if (next > prefix.size) {
                if (sawMediaData)
                    return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.INDEX_NOT_AT_START)
                return ProgressiveMediaAssessment.WaitingForIndex(cursor.toLong())
            }
            cursor = next.toInt()
            if (sawMediaData)
                return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.INDEX_NOT_AT_START)
        }
        return if (boxes >= 4096)
            ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED)
        else ProgressiveMediaAssessment.WaitingForIndex(cursor.toLong())
    }

    private fun looksLikeTransportStream(bytes: ByteArray, syncOffset: Int): Boolean {
        val checked = minOf(8, bytes.size / TS_PACKET_BYTES)
        return checked >= 4 && (0 until checked).all {
            bytes[syncOffset + it * TS_PACKET_BYTES] == 0x47.toByte()
        }
    }

    private fun isAdaptiveManifest(bytes: ByteArray): Boolean {
        val start = String(bytes, 0, minOf(bytes.size, 256), Charsets.UTF_8)
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n').lowercase()
        return start.startsWith("#extm3u") || start.startsWith("<mpd") || start.startsWith("<?xml")
    }

    private fun inspectMatroskaHeader(prefix: ByteArray, totalBytes: Long?): ProgressiveMediaAssessment {
        if (prefix.size < 5) return ProgressiveMediaAssessment.WaitingForIndex(prefix.size.toLong())
        val first = prefix[4].toInt() and 0xff
        if (first == 0) return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED)
        var vintLength = 1
        var marker = 0x80
        while ((first and marker) == 0 && vintLength <= 8) {
            marker = marker ushr 1
            vintLength++
        }
        if (vintLength > 8 || marker == 0)
            return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED)
        if (prefix.size < 4 + vintLength)
            return ProgressiveMediaAssessment.WaitingForIndex(prefix.size.toLong())
        var payloadSize = (first and (marker - 1)).toLong()
        for (index in 1 until vintLength) {
            payloadSize = (payloadSize shl 8) or (prefix[4 + index].toLong() and 0xff)
        }
        val headerEnd = 4L + vintLength + payloadSize
        if (payloadSize == 0L || headerEnd > MAX_INDEX_BYTES)
            return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.INDEX_TOO_LARGE)
        if (totalBytes != null && headerEnd > totalBytes)
            return ProgressiveMediaAssessment.Unsupported(ProgressiveUnavailableReason.CONTAINER_UNSUPPORTED)
        if (headerEnd > prefix.size)
            return ProgressiveMediaAssessment.WaitingForIndex(prefix.size.toLong())
        return ProgressiveMediaAssessment.Ready(ProgressiveMediaKind.MATROSKA_STREAM)
    }

    private fun uint32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xff) shl 24) or
            ((bytes[offset + 1].toLong() and 0xff) shl 16) or
            ((bytes[offset + 2].toLong() and 0xff) shl 8) or
            (bytes[offset + 3].toLong() and 0xff)

    private fun uint64(bytes: ByteArray, offset: Int): Long {
        val high = uint32(bytes, offset)
        val low = uint32(bytes, offset + 4)
        if (high > 0x7fffffffL) return Long.MAX_VALUE
        return (high shl 32) or low
    }

    private fun isType(bytes: ByteArray, offset: Int, expected: String): Boolean =
        offset >= 0 && offset + 4 <= bytes.size && asciiType(bytes, offset) == expected

    private fun asciiType(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, Charsets.US_ASCII)

    private val EBML_HEADER = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte())
}
