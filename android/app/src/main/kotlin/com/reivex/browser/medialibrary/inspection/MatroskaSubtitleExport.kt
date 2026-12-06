package com.reivex.browser.medialibrary.inspection

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * Reads the Matroska S_TEXT/UTF8 mapping with explicit BlockDuration (matroska.org/technical/subtitles.html).
 * All reads are positional. Audio/video payloads and other subtitles are skipped by their EBML ranges.
 */
internal class MatroskaSubtitleExport(
    private val length: Long,
    private val readAt: (Long, ByteArray) -> Unit,
    private val checkActive: () -> Unit,
) {
    data class Track(val number: Long, val language: String?)
    enum class Reason { INVALID_CONTAINER, UNSUPPORTED_TIMING, EMPTY_TRACK, LIMIT, CHANGED_TRACK }
    class Rejected(val reason: Reason) : IOException()

    private data class Element(val id: Long, val from: Long, val to: Long)
    private data class Vint(val value: Long, val bytes: Int)
    private data class Directory(val metadata: List<Track>, val segment: Element, val tickNanos: Long)
    private data class Cue(val text: String, val startMillis: Long, val endMillis: Long)
    private var visited = 0

    fun tracks(): List<Track> = directory().metadata

    fun export(selected: Track): ByteArray {
        val directory = directory()
        if (selected !in directory.metadata) fail(Reason.CHANGED_TRACK)
        var lastStart = -1L
        var ordinal = 0
        val result = ByteArrayOutputStream()
        children(directory.segment) { cluster ->
            if (cluster.id != CLUSTER) return@children
            var timestamp: Long? = null
            children(cluster) inner@{ element ->
                if (element.id == 0xE7L) {
                    if (timestamp != null) fail()
                    timestamp = uint(element)
                }
                if (element.id == 0xA3L && trackNumber(element).value == selected.number) fail(Reason.UNSUPPORTED_TIMING)
                if (element.id != 0xA0L) return@inner
                val cue = readGroup(element, selected, timestamp, directory.tickNanos) ?: return@inner
                if (cue.startMillis < lastStart) fail(Reason.UNSUPPORTED_TIMING)
                lastStart = cue.startMillis
                if (++ordinal > MAX_CUES) fail(Reason.LIMIT)
                val encoded = "$ordinal\n${time(cue.startMillis)} --> ${time(cue.endMillis)}\n${cue.text}\n\n"
                    .toByteArray(Charsets.UTF_8)
                if (result.size() + encoded.size > MAX_OUTPUT_BYTES) fail(Reason.LIMIT)
                result.write(encoded)
            }
        }
        if (ordinal == 0) fail(Reason.EMPTY_TRACK)
        return result.toByteArray()
    }

    private fun directory(): Directory {
        if (length !in 1..MAX_INPUT_BYTES) fail(Reason.LIMIT)
        visited = 0
        val header = elementAt(0, length)
        if (header.id != 0x1A45DFA3L || header.to > 8192L) fail()
        var docType: String? = null
        children(header) { if (it.id == 0x4282L) docType = text(it, 24) }
        if (docType != "matroska") fail()
        var offset = header.to
        var segment: Element? = null
        while (offset < length) {
            val el = elementAt(offset, length, unknownSegment = true)
            if (el.id == SEGMENT) {
                if (segment != null) fail()
                segment = el
            } else if (el.id != 0xECL) fail() // Void
            offset = el.to
        }
        val root = segment ?: fail()
        val ids = hashSetOf<Long>()
        val found = arrayListOf<Track>()
        var scale = 1_000_000L
        var infoSeen = false
        var tracksSeen = false
        children(root) { el ->
            if (el.id == 0x1549A966L) {
                if (infoSeen) fail()
                infoSeen = true
                children(el) { if (it.id == 0x2AD7B1L) scale = uint(it) }
            }
            if (el.id == 0x1654AE6BL) {
                if (tracksSeen) fail()
                tracksSeen = true
                children(el) entries@{ item ->
                    if (item.id != 0xAEL) return@entries
                    val track = readTrack(item)
                    if (!ids.add(track.first)) fail()
                    if (ids.size > MAX_TRACKS) fail(Reason.LIMIT)
                    track.second?.let(found::add)
                }
            }
        }
        if (!tracksSeen || !infoSeen || scale !in 1..1_000_000_000L) fail()
        return Directory(found, root, scale)
    }

    private fun readTrack(entry: Element): Pair<Long, Track?> {
        var number = 0L
        var type = 0L
        var codec: String? = null
        var language: String? = null
        var languageIetf: String? = null
        var simpleTiming = true
        val relevant = hashSetOf<Long>()
        children(entry) { el ->
            when (el.id) {
                0xD7L, 0x83L, 0x86L, 0x22B59CL, 0x22B59DL, 0x23314FL, 0x537FL,
                0x56AAL, 0x56BBL, 0x6D80L, 0x63A2L, 0xE2L -> if (!relevant.add(el.id)) fail()
            }
            when (el.id) {
                0xD7L -> number = uint(el)
                0x83L -> type = uint(el)
                0x86L -> codec = text(el, 64)
                0x22B59CL -> language = language(el)
                0x22B59DL -> languageIetf = language(el)
                // These alter timestamps, decode the payload, or remap tracks.
                0x23314FL, 0x537FL, 0x6D80L, 0xE2L -> simpleTiming = false
                0x56AAL, 0x56BBL -> if (uint(el) != 0L) simpleTiming = false
                0x63A2L -> if (el.from != el.to) simpleTiming = false
            }
        }
        if (number !in 1..Int.MAX_VALUE.toLong()) fail()
        return number to Track(number, languageIetf ?: language)
            .takeIf { simpleTiming && type == 17L && codec == "S_TEXT/UTF8" }
    }

    private fun readGroup(group: Element, selected: Track, clusterTick: Long?, tickNanos: Long): Cue? {
        var block: Element? = null
        var duration: Long? = null
        var padding = false
        children(group) { el ->
            when (el.id) {
                0xA1L -> { if (block != null) fail(); block = el }
                0x9BL -> { if (duration != null) fail(); duration = uint(el) }
                0x75A2L, 0x75A1L -> padding = true // DiscardPadding / BlockAdditions
            }
        }
        val data = block ?: fail()
        val track = trackNumber(data)
        if (track.value != selected.number) return null
        val ticks = clusterTick ?: fail(Reason.UNSUPPORTED_TIMING)
        val durationTicks = duration?.takeIf { it > 0 } ?: fail(Reason.UNSUPPORTED_TIMING)
        val headerStart = data.from + track.bytes
        val header = bytes(headerStart, 3, data.to)
        if (padding || header[2].toInt() and 0x0E != 0) fail(Reason.UNSUPPORTED_TIMING) // Invisible / lacing
        val delta = ByteBuffer.wrap(header).short.toLong()
        val maxTicks = MAX_NANOS / tickNanos
        if (ticks > maxTicks || durationTicks > maxTicks) fail(Reason.LIMIT)
        val start = ticks + delta
        val end = start + durationTicks
        if (start < 0 || end > maxTicks) fail(Reason.UNSUPPORTED_TIMING)
        val startMs = start * tickNanos / 1_000_000L
        val endMs = end * tickNanos / 1_000_000L
        if (endMs <= startMs) fail(Reason.UNSUPPORTED_TIMING)
        val caption = text(Element(0, headerStart + 3L, data.to), MAX_CUE_BYTES).replace("\r\n", "\n").replace('\r', '\n')
        // Blank lines would end an SRT cue. A timing marker inside the text could open another.
        if (caption.lines().any(String::isBlank) || "-->" in caption ||
            caption.any { it.isISOControl() && it != '\n' && it != '\t' }) fail(Reason.UNSUPPORTED_TIMING)
        return Cue(caption, startMs, endMs)
    }

    private fun trackNumber(el: Element) = vint(el.from, el.to, maxBytes = 8, removeMarker = true)

    private fun language(el: Element): String? = text(el, 80).takeIf { it.matches(Regex("[A-Za-z0-9-]{1,63}")) && it != "und" }

    private fun children(parent: Element, inspect: (Element) -> Unit) {
        var offset = parent.from
        while (offset < parent.to) {
            val child = elementAt(offset, parent.to)
            inspect(child)
            offset = child.to
        }
    }

    private fun elementAt(offset: Long, end: Long, unknownSegment: Boolean = false): Element {
        if (++visited > MAX_ELEMENTS) fail(Reason.LIMIT)
        val id = vint(offset, end, maxBytes = 4, removeMarker = false)
        val size = vint(offset + id.bytes, end, maxBytes = 8, removeMarker = true)
        val from = offset + id.bytes + size.bytes
        val unknown = size.value == (1L shl (7 * size.bytes)) - 1L
        if (unknown && !(unknownSegment && id.value == SEGMENT)) fail()
        val actual = if (unknown) end - from else size.value
        if (actual > end - from) fail()
        return Element(id.value, from, from + actual)
    }

    private fun vint(offset: Long, end: Long, maxBytes: Int, removeMarker: Boolean): Vint {
        val first = bytes(offset, 1, end)[0].toInt() and 255
        if (first == 0) fail()
        var marker = 128
        var count = 1
        while (first and marker == 0) { marker = marker shr 1; count++ }
        if (count > maxBytes) fail()
        var value = (if (removeMarker) first and (marker - 1) else first).toLong()
        if (count > 1) for (byte in bytes(offset + 1, count - 1, end)) {
            value = (value shl 8) or (byte.toLong() and 255L)
        }
        return Vint(value, count)
    }

    private fun uint(el: Element): Long {
        if (el.to - el.from !in 1..8) fail()
        var value = 0L
        for (byte in bytes(el.from, (el.to - el.from).toInt(), el.to)) {
            value = (value shl 8) or (byte.toLong() and 255L)
        }
        if (value < 0) fail()
        return value
    }

    private fun text(el: Element, limit: Int): String {
        if (el.to - el.from > limit) fail(Reason.LIMIT)
        return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes(el.from, (el.to - el.from).toInt(), el.to))).toString()
    }

    private fun bytes(offset: Long, size: Int, bound: Long): ByteArray {
        checkActive()
        if (offset < 0 || size < 0 || size > bound - offset) fail()
        return ByteArray(size).also { if (size > 0) readAt(offset, it) }
    }

    private fun time(ms: Long): String = String.format(Locale.ROOT, "%02d:%02d:%02d,%03d",
        ms / 3_600_000L, ms / 60_000L % 60L, ms / 1000L % 60L, ms % 1000L)

    private fun fail(reason: Reason = Reason.INVALID_CONTAINER): Nothing = throw Rejected(reason)

    companion object {
        private const val SEGMENT = 0x18538067L
        private const val CLUSTER = 0x1F43B675L
        const val MAX_INPUT_BYTES = 2L * 1024 * 1024 * 1024
        private const val MAX_OUTPUT_BYTES = 4 * 1024 * 1024
        private const val MAX_CUE_BYTES = 16 * 1024
        private const val MAX_CUES = 10_000
        private const val MAX_TRACKS = 64
        private const val MAX_ELEMENTS = 750_000
        private const val MAX_NANOS = 99L * 3_600_000_000_000
    }
}
