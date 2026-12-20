package com.reivex.browser.downloads

import java.io.IOException

/**
 * What a first HLS segment body actually is, judged only by its first bytes.
 *
 * The TS integrity validator can only say "not MPEG-TS"; a CDN that answers
 * HTTP 200 with an HTML block page, JSON error, gzip body it was told not to
 * send, or fMP4 segments in a playlist without EXT-X-MAP all collapsed into
 * that one message. Classifying the prefix lets the download recover where
 * recovery is safe (gzip, fMP4, displaced sync) and lets the card name the
 * real cause where it is not. Only the kind is ever shown: no host, URL,
 * token or body text leaves this classification.
 */
internal enum class HlsSegmentBodyKind {
    EMPTY, TS, TS_DISPLACED, TS_192, FMP4, FMP4_NO_INIT, GZIP, HTML, JSON, PLAYLIST, TEXT, UNKNOWN, IMAGE_WRAPPED, ZSTD
}

internal data class HlsSegmentBody(val kind: HlsSegmentBodyKind, val syncOffset: Int = 0)

internal fun classifyHlsSegmentBody(prefix: ByteArray): HlsSegmentBody {
    if (prefix.isEmpty()) return HlsSegmentBody(HlsSegmentBodyKind.EMPTY)
    fun u(index: Int) = prefix.getOrNull(index)?.toInt()?.and(0xff) ?: -1
    if (u(0) == 0x1f && u(1) == 0x8b) return HlsSegmentBody(HlsSegmentBodyKind.GZIP)

    // MPEG-TS: sync byte repeating every 188 bytes. A short prefix with a
    // single sync at 0 is trusted to the packet validator, which checks
    // header bits and continuity in detail.
    fun tsSyncAt(offset: Int, packetSize: Int): Boolean {
        if (u(offset) != 0x47) return false
        val second = offset + packetSize
        if (second < prefix.size && u(second) != 0x47) return false
        val third = offset + 2 * packetSize
        if (third < prefix.size && u(third) != 0x47) return false
        return true
    }
    if (tsSyncAt(0, 188)) return HlsSegmentBody(HlsSegmentBodyKind.TS)
    // M2TS/BDAV: 4-byte timestamp before each 188-byte packet.
    if (prefix.size > 4 + 2 * 192 && tsSyncAt(4, 192))
        return HlsSegmentBody(HlsSegmentBodyKind.TS_192, 4)
    // Padding/ID3/encoder junk before the first packet: only accept a
    // displaced sync when it repeats at packet distance, so random binary
    // with a stray 0x47 is not mistaken for video.
    for (offset in 1..4096) {
        if (offset + 2 * 188 < prefix.size && tsSyncAt(offset, 188))
            return HlsSegmentBody(HlsSegmentBodyKind.TS_DISPLACED, offset)
    }

    // ISO-BMFF/fMP4: first box type at offset 4. CMAF segments start with
    // styp/moof; a standalone MP4 segment starts with ftyp.
    if (prefix.size >= 8) {
        val box = String(prefix, 4, 4, Charsets.US_ASCII)
        // ftyp/free/moov: a standalone MP4 segment carrying its own init,
        // safe to switch the output format. styp/moof/mdat/sidx alone are
        // CMAF media fragments whose init (EXT-X-MAP) is missing: naming
        // that beats gluing an unplayable file or blaming MPEG-TS.
        if (box in setOf("ftyp", "free", "skip", "moov"))
            return HlsSegmentBody(HlsSegmentBodyKind.FMP4)
        if (box in setOf("styp", "moof", "mdat", "sidx"))
            return HlsSegmentBody(HlsSegmentBodyKind.FMP4_NO_INIT)
    }

    // Zstd frame (magic or skippable): a Content-Encoding the server was
    // told not to use; named so the card identifies it exactly.
    if (prefix.size >= 4 && u(0) == 0x28 && u(1) == 0xb5 && u(2) == 0x2f && u(3) == 0xfd)
        return HlsSegmentBody(HlsSegmentBodyKind.ZSTD)
    if (prefix.size >= 4 && u(0) in 0x50..0x5f && u(1) == 0x2a && u(2) == 0x4d && u(3) == 0x18)
        return HlsSegmentBody(HlsSegmentBodyKind.ZSTD)
    // Image magic with a non-TS payload: the documented anime-CDN shape
    // (fake PNG/WebP header + transformed TS). Clear TS after the header
    // was already accepted above as TS_DISPLACED.
    if (hlsImageHeaderLength(prefix) != null)
        return HlsSegmentBody(HlsSegmentBodyKind.IMAGE_WRAPPED)

    // Text bodies: block/error pages and API errors served with HTTP 200.
    val text = String(prefix, Charsets.UTF_8)
        .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
    val lower = text.lowercase(java.util.Locale.ROOT)
    if (lower.startsWith("<!doctype") || lower.startsWith("<html") ||
        lower.startsWith("<head") || lower.startsWith("<body") ||
        lower.startsWith("<?xml") || (lower.startsWith("<") && "<html" in lower.take(512)))
        return HlsSegmentBody(HlsSegmentBodyKind.HTML)
    if (text.startsWith("#EXTM3U"))
        return HlsSegmentBody(HlsSegmentBodyKind.PLAYLIST)
    if (text.startsWith("{") || text.startsWith("["))
        return HlsSegmentBody(HlsSegmentBodyKind.JSON)
    val sample = prefix.take(512)
    val printable = sample.count {
        val c = it.toInt() and 0xff
        c in 9..13 || c in 32..126 || c >= 0xc2
    }
    if (sample.isNotEmpty() && printable * 10 >= sample.size * 9)
        return HlsSegmentBody(HlsSegmentBodyKind.TEXT)
    return HlsSegmentBody(HlsSegmentBodyKind.UNKNOWN)
}

/** Specific, safe card cause for a segment body that is not usable media. */
internal class HlsSegmentBodyFailure(
    val kind: HlsSegmentBodyKind,
    // Safe format fingerprint only (magic bytes / encoding token); never
    // host, URL, token or body text.
    val detail: String? = null,
) : IOException(
    when (kind) {
        HlsSegmentBodyKind.HTML ->
            "Segmento HLS retornou página HTML em vez de vídeo (provável bloqueio do servidor)"
        HlsSegmentBodyKind.JSON ->
            "Segmento HLS retornou JSON em vez de vídeo (provável erro ou bloqueio do servidor)"
        HlsSegmentBodyKind.TEXT ->
            "Segmento HLS retornou texto em vez de vídeo (provável erro ou bloqueio do servidor)"
        HlsSegmentBodyKind.PLAYLIST ->
            "Segmento HLS retornou outra playlist em vez de vídeo"
        HlsSegmentBodyKind.FMP4_NO_INIT ->
            "Segmento HLS em MP4 fragmentado sem a inicialização (EXT-X-MAP ausente na playlist)"
        HlsSegmentBodyKind.TS_192 ->
            "Segmento HLS em formato M2TS (pacotes de 192 bytes), ainda não suportado"
        HlsSegmentBodyKind.TS_DISPLACED ->
            "Segmento HLS com sincronização deslocada (IV de criptografia incorreto)"
        HlsSegmentBodyKind.IMAGE_WRAPPED ->
            "Segmento HLS disfarçado de imagem com conteúdo transformado"
        HlsSegmentBodyKind.ZSTD ->
            "Segmento HLS comprimido em zstd sem decodificação disponível"
        HlsSegmentBodyKind.UNKNOWN ->
            "Segmento HLS com conteúdo não reconhecido (não é MPEG-TS nem MP4)"
        else -> "Segmento HLS com conteúdo inesperado"
    }
)

/**
 * Peek at the first bytes of a segment stream and return the stream to
 * actually copy from:
 * - gzip body (server ignored `Accept-Encoding: identity`): decompressed,
 *   then re-classified;
 * - TS with junk before the first sync byte: junk dropped;
 * - fMP4 where TS was expected: [onFmp4] fires so the caller can switch
 *   the output format instead of refusing valid media;
 * - HTML/JSON/text block page or unrecognized binary where TS was
 *   expected: [HlsSegmentBodyFailure] naming the kind, so header-shape
 *   fallback and the card diagnosis see the real cause.
 * When TS is not expected (fMP4/DASH), unknown binary passes through:
 * only the text/block shapes and gzip are intercepted.
 */
internal fun sniffHlsSegmentStream(
    input: java.io.InputStream,
    expectTs: Boolean,
    displacedSyncIsFailure: Boolean = false,
    keepDisplacedPrefix: Boolean = false,
    onFmp4: () -> Unit = {},
): java.io.InputStream {
    val prefix = ByteArray(16384)
    var filled = 0
    while (filled < prefix.size) {
        val n = input.read(prefix, filled, prefix.size - filled)
        if (n < 0) break
        if (n == 0) {
            // CipherInputStream may return 0 while it buffers a block.
            val single = input.read()
            if (single < 0) break
            prefix[filled++] = single.toByte()
        } else filled += n
        // Fill the whole window: the XOR-reversal gate judges ~87 packets,
        // and a short segment simply ends the loop at EOF.
    }
    val head = prefix.copyOf(filled)
    val body = classifyHlsSegmentBody(head)
    fun joined(from: Int = 0): java.io.InputStream =
        java.io.SequenceInputStream(
            java.io.ByteArrayInputStream(head, from, head.size - from), input)
    return when (body.kind) {
        HlsSegmentBodyKind.GZIP -> {
            val decompressed = try {
                java.util.zip.GZIPInputStream(joined())
            } catch (error: IOException) {
                throw IOException("Segmento HLS comprimido inválido", error)
            }
            sniffHlsSegmentStream(decompressed, expectTs,
                displacedSyncIsFailure, keepDisplacedPrefix, onFmp4)
        }
        HlsSegmentBodyKind.TS_DISPLACED -> when {
            // Encrypted segment whose sync only appears displaced: the
            // IV is wrong and the first packet is garbage. Fail so the
            // caller can try another IV derivation instead of silently
            // dropping a packet from every segment.
            displacedSyncIsFailure -> throw HlsSegmentBodyFailure(body.kind)
            // Byte-range continuation: the prefix completes the previous
            // partial packet and must be kept.
            keepDisplacedPrefix -> joined()
            else -> joined(body.syncOffset)
        }
        HlsSegmentBodyKind.FMP4 -> {
            if (expectTs) onFmp4()
            joined()
        }
        HlsSegmentBodyKind.HTML, HlsSegmentBodyKind.JSON,
        HlsSegmentBodyKind.TEXT, HlsSegmentBodyKind.PLAYLIST ->
            throw HlsSegmentBodyFailure(body.kind)
        HlsSegmentBodyKind.FMP4_NO_INIT -> {
            if (expectTs) throw HlsSegmentBodyFailure(body.kind)
            joined()
        }
        HlsSegmentBodyKind.TS_192 -> throw HlsSegmentBodyFailure(body.kind)
        HlsSegmentBodyKind.UNKNOWN, HlsSegmentBodyKind.IMAGE_WRAPPED -> {
            if (!expectTs) joined()
            else recoverTransformedTs(head, input, body.kind)
                ?: throw HlsSegmentBodyFailure(body.kind, hlsMagicDetail(head))
        }
        HlsSegmentBodyKind.ZSTD -> throw HlsSegmentBodyFailure(body.kind)
        HlsSegmentBodyKind.TS, HlsSegmentBodyKind.EMPTY -> joined()
    }
}

/** Length of a fake image header (PNG/WebP/JPEG/GIF), or null. */
internal fun hlsImageHeaderLength(prefix: ByteArray): Int? {
    fun u(i: Int) = prefix.getOrNull(i)?.toInt()?.and(0xff) ?: -1
    return when {
        prefix.size >= 8 && u(0) == 0x89 && u(1) == 0x50 && u(2) == 0x4e && u(3) == 0x47 -> 8
        prefix.size >= 12 && u(0) == 0x52 && u(1) == 0x49 && u(2) == 0x46 && u(3) == 0x46 &&
            u(8) == 0x57 && u(9) == 0x45 && u(10) == 0x42 && u(11) == 0x50 -> 12
        prefix.size >= 3 && u(0) == 0xff && u(1) == 0xd8 && u(2) == 0xff -> 3
        prefix.size >= 6 && u(0) == 0x47 && u(1) == 0x49 && u(2) == 0x46 && u(3) == 0x38 -> 6
        else -> null
    }
}

/** First four bytes as hex: a format fingerprint, safe for the card. */
internal fun hlsMagicDetail(prefix: ByteArray): String? =
    if (prefix.size < 4) null
    else "início " + prefix.take(4).joinToString("") { "%02x".format(it.toInt() and 0xff) }

/**
 * Strict TS gate over a candidate window: at least 8 whole packets, every
 * header well-formed, continuity counters advancing on repeated PIDs.
 * Random/AES binary passes with negligible probability, so a transform
 * that passes this is real media, not an overfit.
 */
internal fun hlsTsWindowValid(bytes: ByteArray, offset: Int = 0): Boolean {
    val packets = (bytes.size - offset) / 188
    if (packets < 8) return false
    val lastCc = HashMap<Int, Int>()
    val pids = HashSet<Int>()
    var transitions = 0
    var goodTransitions = 0
    var signatures = 0
    for (packet in 0 until packets) {
        val at = offset + packet * 188
        fun u(i: Int) = bytes[at + i].toInt() and 0xff
        if (u(0) != 0x47) return false
        val pid = ((u(1) and 0x1f) shl 8) or u(2)
        val control = (u(3) shr 4) and 0x3
        if ((u(3) shr 6) != 0 || control == 0) return false
        if (control >= 2) {
            val adaptation = u(4)
            if (adaptation > if (control == 3) 182 else 183) return false
        }
        pids += pid
        if (pids.size > 32) return false
        val payloadAt = when (control) {
            1 -> 4
            3 -> 5 + u(4)
            else -> -1
        }
        if (payloadAt in 4..180 && (u(1) and 0x40) != 0 &&
            u(payloadAt) == 0 && u(payloadAt + 1) == 0 && u(payloadAt + 2) == 1)
            signatures++
        if (pid == 0 && payloadAt in 4..180 && u(payloadAt) == 0) signatures++
        if (control == 1 || control == 3) {
            val cc = u(3) and 0x0f
            val previous = lastCc.put(pid, cc)
            if (previous != null) {
                transitions++
                if (cc == (previous + 1) % 16 || cc == previous) goodTransitions++
            }
        }
    }
    // Header-only overfit must not pass: real TS carries PES/PSI
    // signatures inside the window, a wrong mask destroys them.
    if (signatures == 0) return false
    return transitions == 0 || goodTransitions * 10 >= transitions * 9
}

private fun hlsXorScore(head: ByteArray, offset: Int, key: ByteArray): Int {
    val packets = (head.size - offset) / 188
    var score = 0
    val lastCc = HashMap<Int, Int>()
    val pids = HashSet<Int>()
    for (packet in 0 until packets) {
        val at = offset + packet * 188
        fun u(i: Int): Int {
            val pos = at + i - offset
            return (head[at + i].toInt() xor key[pos % key.size].toInt()) and 0xff
        }
        if (u(0) == 0x47) score += 20 else score -= 20
        val control = (u(3) shr 4) and 0x3
        if ((u(3) shr 6) == 0) score += 3
        if (control in 1..3) score += 3
        if (control >= 2) {
            val adaptation = u(4)
            if (adaptation <= if (control == 3) 182 else 183) score += 2
            // Adaptation stuffing is 0xFF: a strong known-plaintext crib.
            if (adaptation > 1 && at + 6 < head.size && u(6) == 0xff) score += 2
            var stuffing = 0
            for (i in 6..minOf(4 + adaptation, 40)) {
                if (at + i < head.size && u(i) == 0xff) stuffing++
            }
            score += stuffing
        }
        // PES start code on payload-unit-start packets.
        if ((u(1) and 0x40) != 0 && control == 1 && at + 6 < head.size &&
            u(4) == 0 && u(5) == 0 && u(6) == 1) score += 12
        // PID set stays small and continuity counters advance: the
        // discriminators that pin the residues sync cribs cannot.
        val pid = ((u(1) and 0x1f) shl 8) or u(2)
        if (pid in pids) score += 4 else if (pids.size < 8) score += 1
        pids += pid
        if (control == 1 || control == 3) {
            val cc = u(3) and 0x0f
            val previous = lastCc.put(pid, cc)
            if (previous != null) {
                if (cc == (previous + 1) % 16) score += 8
                else if (cc == previous) score += 2
                else score -= 4
            }
        }
    }
    return score
}

/**
 * Recover a repeating-XOR mask (the documented anime-CDN obfuscation:
 * fake image header + XOR, preview segments clear) from the known TS
 * sync byte every 188 bytes plus header scoring. Generic per segment:
 * no site mask is hardcoded, so mask rotation is survived. Returns the
 * payload offset and mask only if the strict gate passes.
 */
internal fun hlsSolveXorMask(head: ByteArray): Pair<Int, ByteArray>? {
    val structured = sortedSetOf(0, 67, 70)
    hlsImageHeaderLength(head)?.let { structured += it }
    val lengths = intArrayOf(1, 2, 3, 4, 6, 8, 12, 16, 24, 32)
    for (length in lengths) {
        val offsets = if (length == 1) (0..4096).toList() else structured.toList()
        for (offset in offsets) {
            if (head.size - offset < 8 * 188) continue
            val key = ByteArray(length)
            val known = BooleanArray(length)
            var packet = 0
            while (offset + packet * 188 < head.size) {
                val residue = (packet * 188) % length
                if (!known[residue]) {
                    key[residue] = (head[offset + packet * 188].toInt() xor 0x47).toByte()
                    known[residue] = true
                }
                packet++
            }
            if (length > 1) {
                // Coordinate ascent on header score for the residues the
                // sync cribs did not fix.
                repeat(3) {
                    for (residue in 0 until length) {
                        var best = key[residue]
                        var bestScore = hlsXorScore(head, offset, key)
                        for (candidate in 0..255) {
                            if (candidate == (best.toInt() and 0xff)) continue
                            key[residue] = candidate.toByte()
                            val score = hlsXorScore(head, offset, key)
                            if (score > bestScore) {
                                bestScore = score
                                best = candidate.toByte()
                            }
                        }
                        key[residue] = best
                    }
                }
            }
            val plain = ByteArray(head.size - offset) { i ->
                (head[offset + i].toInt() xor key[i % length].toInt()).toByte()
            }
            if (hlsTsWindowValid(plain)) return offset to key
        }
    }
    return null
}

private class HlsXorInputStream(
    private val input: java.io.InputStream,
    private val key: ByteArray,
    private var position: Long,
) : java.io.InputStream() {
    override fun read(): Int {
        val value = input.read()
        if (value < 0) return -1
        val out = value xor (key[(position % key.size).toInt()].toInt() and 0xff)
        position++
        return out
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = input.read(buffer, offset, length)
        if (count <= 0) return count
        for (i in 0 until count) {
            buffer[offset + i] = (buffer[offset + i].toInt() xor
                key[((position + i) % key.size).toInt()].toInt()).toByte()
        }
        position += count
        return count
    }

    override fun close() = input.close()
}

/**
 * Last-resort recovery for an unknown binary segment where TS was
 * expected: repeating-XOR reversal, then trial deflate/brotli decode
 * (a server ignoring `Accept-Encoding: identity`). Every candidate is
 * accepted only through the strict TS gate / re-classification, before
 * any byte is committed by the caller.
 */
private fun recoverTransformedTs(
    head: ByteArray,
    input: java.io.InputStream,
    kind: HlsSegmentBodyKind,
): java.io.InputStream? {
    hlsSolveXorMask(head)?.let { (offset, key) ->
        val plain = ByteArray(head.size - offset) { i ->
            (head[offset + i].toInt() xor key[i % key.size].toInt()).toByte()
        }
        return java.io.SequenceInputStream(
            java.io.ByteArrayInputStream(plain),
            HlsXorInputStream(input, key, plain.size.toLong()),
        )
    }
    // Trial decode: zlib by its header check, otherwise brotli (which
    // has no magic). A failed trial throws the original failure, so
    // consuming the stream is safe.
    val joined = java.io.SequenceInputStream(java.io.ByteArrayInputStream(head), input)
    val zlib = head.size >= 2 && (head[0].toInt() and 0x0f) == 8 &&
        (((head[0].toInt() and 0xff) shl 8) or (head[1].toInt() and 0xff)) % 31 == 0
    val decoded = if (zlib) java.util.zip.InflaterInputStream(joined)
        else org.brotli.dec.BrotliInputStream(joined)
    return try {
        sniffHlsSegmentStream(decoded, expectTs = true)
    } catch (_: Exception) {
        null
    }
}

/**
 * Decode a declared Content-Encoding (outermost layer, before any AES
 * decrypt). The request asks for identity, but some CDNs compress anyway;
 * gzip was already handled by magic bytes, deflate/brotli were not.
 * Zstd has no decoder in the app and is named instead of guessed.
 */
internal fun hlsDecodeContentEncoding(
    input: java.io.InputStream,
    header: String?,
): java.io.InputStream {
    if (header.isNullOrBlank()) return input
    var stream = input
    // Codings are listed in application order; decode in reverse.
    for (token in header.split(',').map { it.trim().lowercase(java.util.Locale.ROOT) }.reversed()) {
        stream = when (token) {
            "", "identity" -> stream
            "gzip", "x-gzip" -> try {
                java.util.zip.GZIPInputStream(stream)
            } catch (error: IOException) {
                throw IOException("Segmento HLS comprimido inválido", error)
            }
            "deflate" -> java.util.zip.InflaterInputStream(stream)
            "br" -> org.brotli.dec.BrotliInputStream(stream)
            "zstd" -> throw HlsSegmentBodyFailure(HlsSegmentBodyKind.ZSTD)
            else -> throw IOException("Codificação de conteúdo HLS não suportada: $token")
        }
    }
    return stream
}
