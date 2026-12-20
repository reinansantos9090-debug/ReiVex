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
    EMPTY, TS, TS_DISPLACED, TS_192, FMP4, FMP4_NO_INIT, GZIP, HTML, JSON, PLAYLIST, TEXT, UNKNOWN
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
internal class HlsSegmentBodyFailure(val kind: HlsSegmentBodyKind) : IOException(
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
        // Enough to classify: sync repetition needs 3 packets, text and
        // box signatures need far less. Stop early on a short segment.
        if (filled >= 8192) break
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
        HlsSegmentBodyKind.UNKNOWN -> {
            if (expectTs) throw HlsSegmentBodyFailure(body.kind)
            joined()
        }
        HlsSegmentBodyKind.TS, HlsSegmentBodyKind.EMPTY -> joined()
    }
}
