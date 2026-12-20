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
            // Clear TS inside an image wrapper: chunk CRC/IEND bytes trail
            // the payload, so go through full-body recovery (which trims
            // to whole packets) instead of gluing the trailer.
            expectTs && !keepDisplacedPrefix && hlsImageHeaderLength(head) != null ->
                recoverTransformedTs(head, input, HlsSegmentBodyKind.IMAGE_WRAPPED)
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
    // signatures inside the window, a wrong mask destroys them. A large
    // window with near-perfect continuity is equally decisive (some
    // encoders emit no PUSI/PAT inside a short window).
    if (signatures == 0 &&
        !(packets >= 64 && transitions >= 40 && goodTransitions * 20 >= transitions * 19))
        return false
    return transitions == 0 || goodTransitions * 10 >= transitions * 9
}

internal enum class HlsMaskOp { XOR, SUB, ADD }

private fun hlsMaskDecode(cipher: Int, key: Int, op: HlsMaskOp): Int = when (op) {
    HlsMaskOp.XOR -> cipher xor key
    HlsMaskOp.SUB -> (cipher - key) and 0xff
    HlsMaskOp.ADD -> (cipher + key) and 0xff
}

private fun hlsMaskKeyForSync(cipher: Int, op: HlsMaskOp): Int = when (op) {
    HlsMaskOp.XOR -> cipher xor 0x47
    HlsMaskOp.SUB -> (cipher - 0x47) and 0xff
    HlsMaskOp.ADD -> (0x47 - cipher) and 0xff
}

private fun hlsMaskScore(head: ByteArray, offset: Int, key: ByteArray, op: HlsMaskOp): Int {
    val packets = minOf((head.size - offset) / 188, 48)
    var score = 0
    val lastCc = HashMap<Int, Int>()
    val pids = HashSet<Int>()
    for (packet in 0 until packets) {
        val at = offset + packet * 188
        fun u(i: Int): Int {
            val pos = at + i - offset
            return hlsMaskDecode(head[at + i].toInt() and 0xff,
                key[pos % key.size].toInt() and 0xff, op)
        }
        if (u(0) == 0x47) score += 20 else score -= 20
        val control = (u(3) shr 4) and 0x3
        if ((u(3) shr 6) == 0) score += 3
        if (control in 1..3) score += 3
        if (control >= 2) {
            val adaptation = u(4)
            if (adaptation <= if (control == 3) 182 else 183) score += 2
            if (adaptation > 1 && at + 6 < head.size && u(6) == 0xff) score += 2
            var stuffing = 0
            for (i in 6..minOf(4 + adaptation, 40)) {
                if (at + i < head.size && u(i) == 0xff) stuffing++
            }
            score += stuffing
        }
        if ((u(1) and 0x40) != 0 && control in 1..3 && at + 6 < head.size) {
            val payloadAt = if (control == 1) 4 else 5 + u(4)
            if (payloadAt in 4..180 && at + payloadAt + 2 < head.size &&
                u(payloadAt) == 0 && u(payloadAt + 1) == 0 && u(payloadAt + 2) == 1)
                score += 12
        }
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

internal data class HlsMaskSolution(val offset: Int, val key: ByteArray, val op: HlsMaskOp)

/**
 * Recover a repeating mask (XOR, or modular add/subtract) at any payload
 * offset. The previous solver only tried offsets {0,8,67,70} for masks
 * longer than one byte, so a real PNG wrapper (IHDR/chunks/IEND/padding
 * before the payload) guaranteed failure. Now every offset up to 8 KiB
 * is pre-filtered by sync-byte consistency -- for a wrong offset/length
 * the key bytes implied by the 0x47 sync every 188 bytes contradict each
 * other almost immediately -- and only consistent candidates pay for
 * coordinate ascent and the strict TS gate.
 */
internal fun hlsSolveMask(
    head: ByteArray,
    extraOffsets: Collection<Int> = emptyList(),
): HlsMaskSolution? {
    val structured = sortedSetOf(0, 33, 67, 70)
    hlsImageHeaderLength(head)?.let { structured += it }
    structured += extraOffsets.filter { it in 0 until head.size }
    val scanLengths = intArrayOf(1, 2, 3, 4, 6, 8, 12, 16, 24, 32, 48, 64)
    val structuredLengths = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 10, 12, 14, 16, 20, 24, 28, 32, 40, 48, 56, 64, 96, 128)

    fun attempt(offset: Int, length: Int, op: HlsMaskOp): HlsMaskSolution? {
        if (head.size - offset < 8 * 188) return null
        val key = ByteArray(length)
        val known = BooleanArray(length)
        var packet = 0
        while (offset + packet * 188 < head.size && packet < 96) {
            val residue = (packet * 188) % length
            val implied = hlsMaskKeyForSync(head[offset + packet * 188].toInt() and 0xff, op)
            if (known[residue]) {
                if ((key[residue].toInt() and 0xff) != implied) return null
            } else {
                key[residue] = implied.toByte()
                known[residue] = true
            }
            packet++
        }
        if (length > 1) {
            // Header sanity before paying for ascent: with sync residues
            // fixed, a real transform already scores clearly positive.
            if (hlsMaskScore(head, offset, key, op) < 0) return null
            repeat(3) {
                for (residue in 0 until length) {
                    if (known[residue]) continue
                    var best = key[residue]
                    var bestScore = hlsMaskScore(head, offset, key, op)
                    for (candidate in 0..255) {
                        if (candidate == (best.toInt() and 0xff)) continue
                        key[residue] = candidate.toByte()
                        val score = hlsMaskScore(head, offset, key, op)
                        if (score > bestScore) {
                            bestScore = score
                            best = candidate.toByte()
                        }
                    }
                    key[residue] = best
                }
            }
        }
        val window = minOf(head.size - offset, 65536)
        val plain = ByteArray(window) { i ->
            hlsMaskDecode(head[offset + i].toInt() and 0xff,
                key[i % length].toInt() and 0xff, op).toByte()
        }
        return if (hlsTsWindowValid(plain)) HlsMaskSolution(offset, key, op) else null
    }

    // Structured offsets first, all ops and lengths.
    for (op in HlsMaskOp.values())
        for (length in structuredLengths)
            for (offset in structured)
                attempt(offset, length, op)?.let { return it }
    // Then scan every offset for XOR (the documented transform).
    val maxOffset = minOf(8192, head.size - 8 * 188)
    if (maxOffset > 0) {
        for (length in scanLengths)
            for (offset in 0..maxOffset) {
                if (offset in structured) continue
                attempt(offset, length, HlsMaskOp.XOR)?.let { return it }
            }
    }
    return null
}

internal fun hlsSolveXorMask(head: ByteArray): Pair<Int, ByteArray>? =
    hlsSolveMask(head)?.takeIf { it.op == HlsMaskOp.XOR }?.let { it.offset to it.key }

private fun hlsApplyMask(bytes: ByteArray, solution: HlsMaskSolution): ByteArray =
    ByteArray(bytes.size - solution.offset) { i ->
        hlsMaskDecode(bytes[solution.offset + i].toInt() and 0xff,
            solution.key[i % solution.key.size].toInt() and 0xff, solution.op).toByte()
    }

/** Parsed PNG chunk layout: offsets only, never chunk text. */
internal class HlsPngLayout(
    val width: Int, val height: Int, val bitDepth: Int, val colorType: Int,
    val chunkEnds: List<Int>, val iendEnd: Int?,
    val idat: ByteArray?, val ancillary: List<ByteArray>,
)

internal fun hlsParsePng(bytes: ByteArray): HlsPngLayout? {
    if (bytes.size < 8) return null
    val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    for (i in 0 until 8) if (bytes[i] != signature[i]) return null
    fun u32(at: Int): Long =
        ((bytes[at].toLong() and 0xff) shl 24) or ((bytes[at + 1].toLong() and 0xff) shl 16) or
            ((bytes[at + 2].toLong() and 0xff) shl 8) or (bytes[at + 3].toLong() and 0xff)
    var width = 0; var height = 0; var bitDepth = 0; var colorType = 0
    val ends = ArrayList<Int>()
    var iendEnd: Int? = null
    val idat = java.io.ByteArrayOutputStream()
    var hasIdat = false
    val ancillary = ArrayList<ByteArray>()
    var at = 8
    var chunks = 0
    while (at + 12 <= bytes.size && chunks < 4096) {
        val length = u32(at)
        if (length > bytes.size.toLong()) break
        val type = String(bytes, at + 4, 4, Charsets.US_ASCII)
        val dataStart = at + 8
        val dataEnd = dataStart + length.toInt()
        if (dataEnd + 4 > bytes.size) break
        when (type) {
            "IHDR" -> if (length >= 13) {
                width = u32(dataStart).toInt(); height = u32(dataStart + 4).toInt()
                bitDepth = bytes[dataStart + 8].toInt() and 0xff
                colorType = bytes[dataStart + 9].toInt() and 0xff
            }
            "IDAT" -> { hasIdat = true; idat.write(bytes, dataStart, length.toInt()) }
            "IEND" -> iendEnd = dataEnd + 4
            "PLTE", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "bKGD",
            "hIST", "pHYs", "sPLT", "tIME" -> Unit
            else -> if (length in 1..(64 * 1024 * 1024))
                ancillary += bytes.copyOfRange(dataStart, dataEnd)
        }
        at = dataEnd + 4
        ends += at
        chunks++
        if (type == "IEND") break
    }
    if (chunks == 0) return null
    return HlsPngLayout(width, height, bitDepth, colorType, ends, iendEnd,
        if (hasIdat) idat.toByteArray() else null, ancillary)
}

private fun hlsInflateBounded(data: ByteArray, cap: Int = 128 * 1024 * 1024): ByteArray? {
    for (nowrap in listOf(false, true)) {
        try {
            val inflater = java.util.zip.Inflater(nowrap)
            inflater.setInput(data)
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buffer)
                if (n == 0) break
                out.write(buffer, 0, n)
                if (out.size() > cap) { inflater.end(); return null }
            }
            inflater.end()
            val result = out.toByteArray()
            if (result.isNotEmpty()) return result
        } catch (_: Exception) { /* try raw deflate next */ }
    }
    return null
}

/** Undo PNG scanline filters so TS hidden in pixels becomes contiguous. */
private fun hlsUnfilterPng(layout: HlsPngLayout, inflated: ByteArray): ByteArray? {
    val channels = when (layout.colorType) {
        0, 3 -> 1; 2 -> 3; 4 -> 2; 6 -> 4; else -> return null
    }
    if (layout.bitDepth != 8 && layout.bitDepth != 16) return null
    val bpp = channels * (layout.bitDepth / 8)
    val rowBytes = layout.width.toLong() * bpp
    if (layout.width <= 0 || layout.height <= 0 || rowBytes > 64 * 1024 * 1024) return null
    val stride = rowBytes.toInt() + 1
    if (inflated.size < stride * layout.height) return null
    val out = ByteArray(rowBytes.toInt() * layout.height)
    var previous = ByteArray(rowBytes.toInt())
    for (row in 0 until layout.height) {
        val filter = inflated[row * stride].toInt() and 0xff
        val line = inflated.copyOfRange(row * stride + 1, row * stride + 1 + rowBytes.toInt())
        for (i in line.indices) {
            val left = if (i >= bpp) line[i - bpp].toInt() and 0xff else 0
            val up = previous[i].toInt() and 0xff
            val upLeft = if (i >= bpp) previous[i - bpp].toInt() and 0xff else 0
            val predictor = when (filter) {
                0 -> 0; 1 -> left; 2 -> up; 3 -> (left + up) / 2
                4 -> {
                    val p = left + up - upLeft
                    val pa = kotlin.math.abs(p - left)
                    val pb = kotlin.math.abs(p - up)
                    val pc = kotlin.math.abs(p - upLeft)
                    if (pa <= pb && pa <= pc) left else if (pb <= pc) up else upLeft
                }
                else -> return null
            }
            line[i] = ((line[i].toInt() and 0xff) + predictor).toByte()
        }
        line.copyInto(out, row * rowBytes.toInt())
        previous = line
    }
    return out
}

private fun hlsTrimToPackets(bytes: ByteArray): ByteArray {
    val whole = bytes.size / 188 * 188
    return if (whole >= 8 * 188 && whole < bytes.size) bytes.copyOf(whole) else bytes
}

/**
 * Try every documented reversal on a complete segment body. A candidate
 * is accepted only through the strict TS gate, so a block page or a real
 * image is never saved as video.
 */
internal fun hlsRecoverSegmentBytes(bytes: ByteArray, depth: Int = 0): ByteArray? {
    if (bytes.size < 8 * 188) {
        // A compressed segment can be far smaller than its TS payload.
        if (depth >= 2) return null
        val inflated = hlsInflateBounded(bytes)
            ?: try {
                java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes)).readBytes()
            } catch (_: Exception) { null }
            ?: try {
                org.brotli.dec.BrotliInputStream(java.io.ByteArrayInputStream(bytes)).readBytes()
            } catch (_: Exception) { null }
        return inflated?.let { hlsRecoverSegmentBytes(it, depth + 1) }
    }
    val layout = hlsParsePng(bytes)
    val structured = ArrayList<Int>()
    layout?.let {
        structured += it.chunkEnds
        it.iendEnd?.let { end ->
            structured += end
            var padded = end
            while (padded < bytes.size && bytes[padded] == 0xff.toByte()) padded++
            if (padded > end) structured += padded
        }
    }
    // Clear TS at any offset (wrapper header, IEND, padding).
    val clearOffsets = (structured + listOf(0) + listOfNotNull(hlsImageHeaderLength(bytes)))
        .distinct().sorted()
    for (offset in clearOffsets) {
        if (offset in 0 until bytes.size - 8 * 188 &&
            hlsTsWindowValid(bytes, offset))
            return hlsTrimToPackets(bytes.copyOfRange(offset, bytes.size))
    }
    // Repeating mask at structured or scanned offsets.
    hlsSolveMask(bytes, structured)?.let { solution ->
        return hlsTrimToPackets(hlsApplyMask(bytes, solution))
    }
    if (depth >= 2) return null
    // PNG-carried payloads: ancillary chunks, IDAT raw and unfiltered.
    if (layout != null) {
        val candidates = ArrayList<ByteArray>()
        for (chunk in layout.ancillary) {
            candidates += chunk
            val nul = chunk.indexOf(0)
            val payload = if (nul in 0 until chunk.size - 1)
                chunk.copyOfRange(nul + 1, chunk.size) else chunk
            candidates += payload
            hlsInflateBounded(payload)?.let { candidates += it }
            runCatching {
                java.util.Base64.getMimeDecoder().decode(
                    String(payload, Charsets.US_ASCII).trim())
            }.getOrNull()?.takeIf { it.size >= 8 * 188 }?.let { candidates += it }
        }
        layout.idat?.let { idat ->
            hlsInflateBounded(idat)?.let { inflated ->
                candidates += inflated
                hlsUnfilterPng(layout, inflated)?.let { candidates += it }
            }
        }
        for (candidate in candidates)
            hlsRecoverSegmentBytes(candidate, depth + 1)?.let { return it }
    }
    // Compression at wrapper offsets (zlib/gzip/brotli without header).
    for (offset in clearOffsets) {
        if (offset >= bytes.size) continue
        val slice = if (offset == 0) bytes else bytes.copyOfRange(offset, bytes.size)
        val inflated = hlsInflateBounded(slice)
            ?: try {
                java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(slice))
                    .readBytes().takeIf { it.size in 8 * 188..128 * 1024 * 1024 }
            } catch (_: Exception) { null }
            ?: try {
                org.brotli.dec.BrotliInputStream(java.io.ByteArrayInputStream(slice))
                    .readBytes().takeIf { it.size in 8 * 188..128 * 1024 * 1024 }
            } catch (_: Exception) { null }
        if (inflated != null)
            hlsRecoverSegmentBytes(inflated, depth + 1)?.let { return it }
    }
    // Cheap byte transforms on wrapper slices.
    for (offset in clearOffsets) {
        if (offset >= bytes.size - 8 * 188) continue
        val slice = bytes.copyOfRange(offset, bytes.size)
        val transforms: List<(ByteArray) -> ByteArray> = listOf(
            { b: ByteArray -> ByteArray(b.size) { (b[it].toInt() xor 0xff).toByte() } },
            { b: ByteArray -> ByteArray(b.size) { val v = b[it].toInt() and 0xff; ((v shl 4) or (v shr 4)).toByte() } },
            { b: ByteArray -> ByteArray(b.size) { Integer.reverse(b[it].toInt() and 0xff).ushr(24).toByte() } },
        ) + (1..7).map { shift ->
            { b: ByteArray -> ByteArray(b.size) {
                val v = b[it].toInt() and 0xff
                ((v shl shift) or (v shr (8 - shift))).toByte()
            } }
        } + listOf(2, 4, 8, 16, 32, 64, 128, 188, 256, 512, 1024).map { block ->
            { b: ByteArray ->
                val out = b.copyOf()
                var start = 0
                while (start < b.size) {
                    val end = minOf(start + block, b.size)
                    for (i in 0 until (end - start) / 2) {
                        val tmp = out[start + i]
                        out[start + i] = out[end - 1 - i]
                        out[end - 1 - i] = tmp
                    }
                    start += block
                }
                out
            }
        }
        for (transform in transforms) {
            val candidate = transform(slice)
            if (hlsTsWindowValid(candidate)) return hlsTrimToPackets(candidate)
        }
    }
    return null
}

/** Safe, decisive diagnosis for the card: sizes/layout only, no content. */
internal fun hlsBodyDiagnosis(bytes: ByteArray): String {
    val size = if (bytes.size >= 1024 * 1024)
        "%.1f MB".format(java.util.Locale.ROOT, bytes.size / 1048576.0)
    else "${bytes.size / 1024} KB"
    val counts = IntArray(256)
    val sample = minOf(bytes.size, 65536)
    for (i in 0 until sample) counts[bytes[i].toInt() and 0xff]++
    var entropy = 0.0
    for (count in counts) if (count > 0) {
        val p = count.toDouble() / sample
        entropy -= p * (kotlin.math.ln(p) / kotlin.math.ln(2.0))
    }
    val layout = hlsParsePng(bytes)
    val png = if (layout == null) "sem PNG válido"
    else "PNG ${layout.width}×${layout.height}, IEND em ${layout.iendEnd ?: -1}, " +
        "restam ${layout.iendEnd?.let { bytes.size - it } ?: 0} bytes"
    return "$size recebidos, $png, entropia " +
        "%.1f".format(java.util.Locale.ROOT, entropy) +
        ", resto mod188=${bytes.size % 188}"
}

/**
 * Last-resort recovery for an unknown binary segment where TS was
 * expected. The whole segment is read (bounded) because the payload may
 * start after PNG chunks/IEND/padding or live inside IDAT -- none of
 * which a 16 KiB head window can judge. Every candidate must pass the
 * strict TS gate before any byte is committed by the caller; failure
 * throws with a safe size/layout diagnosis for the card.
 */
private fun recoverTransformedTs(
    head: ByteArray,
    input: java.io.InputStream,
    kind: HlsSegmentBodyKind,
): java.io.InputStream {
    val cap = 64 * 1024 * 1024
    val out = java.io.ByteArrayOutputStream()
    out.write(head)
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        out.write(buffer, 0, n)
        if (out.size() > cap)
            throw HlsSegmentBodyFailure(kind,
                "mais de 64 MB recebidos sem formato reconhecido")
    }
    val bytes = out.toByteArray()
    val recovered = hlsRecoverSegmentBytes(bytes)?.let { hlsTrimToPackets(it) }
        ?: throw HlsSegmentBodyFailure(kind, hlsBodyDiagnosis(bytes))
    return java.io.ByteArrayInputStream(recovered)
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
