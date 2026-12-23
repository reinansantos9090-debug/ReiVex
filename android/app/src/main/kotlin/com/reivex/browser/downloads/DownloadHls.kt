package com.reivex.browser.downloads

import com.reivex.browser.proxy.DownloadTransferProxy

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URL
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Conservative retry shape for a first HLS segment a CDN refused under the
 * full captured header set: only User-Agent and Referer survive (the shape
 * cross-origin segments had before Origin/custom forwarding existed).
 * Fewer headers can only lose hotlink credit, never leak more.
 */
internal fun conservativeHlsHeaders(
    headers: Map<String, String>,
    conservative: Boolean,
): Map<String, String> = if (!conservative) headers else headers.filterKeys {
    it.equals("User-Agent", true) || it.equals("Referer", true)
}

/**
 * Header shapes tried, in order, for a refused first segment: the full
 * captured set, then User-Agent + Referer, then User-Agent alone (some
 * CDNs block a foreign Referer outright). Each step sends strictly less,
 * so fallback can only lose hotlink credit, never leak more.
 */
internal fun hlsAttemptHeaders(headers: Map<String, String>, attempt: Int): Map<String, String> =
    when (attempt) {
        0 -> headers
        1 -> conservativeHlsHeaders(headers, conservative = true)
        else -> headers.filterKeys { it.equals("User-Agent", true) }
    }

/**
 * Whether a failed first segment is worth one immediate conservative retry:
 * a plain IOException (empty/invalid body, redirect loop, protocol error)
 * with zero confirmed bytes. Typed network failures, HTTP refusals and
 * pauses keep their existing handling; retrying those with fewer headers
 * would only repeat the same outcome slower.
 */
internal fun hlsConservativeRetryWorthTrying(error: Exception): Boolean =
    error is IOException &&
        error !is DownloadRetryableHttpFailure &&
        error !is DownloadPermanentHttpFailure &&
        error !is DownloadDestinationBlockedFailure &&
        error !is java.net.UnknownHostException &&
        error !is java.net.SocketTimeoutException &&
        error !is java.net.ConnectException &&
        error !is java.net.SocketException &&
        error !is javax.net.ssl.SSLException &&
        error !is java.io.EOFException

/**
 * How one segment attempt differs from the plain first try. A segment deep
 * into the playlist can start failing exactly like a refused first segment
 * (CDN anti-hotlink/obfuscation kicking in after a few preview segments, a
 * key rotated under the same URI, an encoder IV convention that only shows
 * once encryption starts mid-playlist), so the recovery shapes are not
 * limited to segment zero: they only ever send fewer headers, refetch the
 * key over the same HTTPS-only path, or try another standard IV derivation,
 * and the body classifier + TS validator still judge every attempt.
 */
internal enum class HlsIvMode { DECLARED, SEQUENCE, ZERO, INDEX }

internal data class HlsSegmentAttempt(
    val headerAttempt: Int,
    val freshKey: Boolean,
    val ivMode: HlsIvMode,
    // Segment declared AES-128 but actually served clear (ad insertion
    // without METHOD=NONE is a classic packager bug), or declared clear
    // but still encrypted with the previous segment's key.
    val plaintext: Boolean = false,
    val previousKey: Boolean = false,
)

internal fun hlsSegmentAttempts(
    encrypted: Boolean,
    explicitIv: Boolean,
    sequence: Long,
    index: Int,
    hasPreviousKey: Boolean = false,
): List<HlsSegmentAttempt> {
    val attempts = mutableListOf(
        HlsSegmentAttempt(0, freshKey = false, HlsIvMode.DECLARED),
        HlsSegmentAttempt(1, freshKey = true, HlsIvMode.DECLARED),
    )
    if (encrypted) {
        // Encoders in the wild disagree with RFC 8216 here: an explicit IV
        // that is really the sequence number, a zero IV, or the local
        // segment index instead of the media sequence. Each candidate is
        // only accepted if the decrypted body classifies as real media.
        if (explicitIv)
            attempts += HlsSegmentAttempt(1, freshKey = true, HlsIvMode.SEQUENCE)
        if (explicitIv || sequence != 0L)
            attempts += HlsSegmentAttempt(1, freshKey = true, HlsIvMode.ZERO)
        if (index.toLong() != sequence)
            attempts += HlsSegmentAttempt(1, freshKey = true, HlsIvMode.INDEX)
    }
    if (encrypted)
        attempts += HlsSegmentAttempt(1, freshKey = false, HlsIvMode.DECLARED,
            plaintext = true)
    else if (hasPreviousKey)
        attempts += HlsSegmentAttempt(1, freshKey = true, HlsIvMode.DECLARED,
            previousKey = true)
    attempts += HlsSegmentAttempt(2, freshKey = true, HlsIvMode.DECLARED)
    return attempts
}

/**
 * Whether a failed segment is worth the next recovery shape. A classified
 * body failure (block page, unknown binary, fragment without init) is
 * decided from the first bytes, before anything is committed, so retrying
 * it mid-playlist costs one sniff, not a re-download, and the completed
 * segments before it stay committed. Other plain-IO refusals keep the
 * original first-segment-only rule. M2TS is a real format this app does
 * not convert; no header/key/IV shape changes it.
 */
internal fun hlsSegmentRetryWorthTrying(error: Exception, index: Int, count: Long): Boolean =
    if (error is HlsSegmentBodyFailure) error.kind != HlsSegmentBodyKind.TS_192
    else index == 0 && count == 0L && hlsConservativeRetryWorthTrying(error)

/** Short, safe card cause naming where the playlist stopped and what the
 * playlist declared, so the next screenshot identifies the failure without
 * exposing host, URL or token. */
internal fun hlsSegmentFailureMessage(
    error: HlsSegmentBodyFailure,
    index: Int,
    total: Int,
    encrypted: Boolean,
    explicitIv: Boolean,
    discontinuityBefore: Boolean,
    keyRedeclared: Boolean = false,
): String {
    val where = "Segmento HLS ${index + 1}/$total"
    val crypto = when {
        !encrypted -> "sem criptografia declarada"
        explicitIv -> "AES-128 com IV declarado"
        else -> "AES-128 sem IV declarado"
    }
    val breakNote = (if (discontinuityBefore) ", após discontinuity" else "") +
        (if (keyRedeclared) ", chave redeclarada" else "")
    return when (error.kind) {
        HlsSegmentBodyKind.UNKNOWN ->
            "$where com conteúdo não reconhecido ($crypto$breakNote)"
        HlsSegmentBodyKind.HTML -> "$where retornou página HTML em vez de vídeo ($crypto)"
        HlsSegmentBodyKind.JSON -> "$where retornou JSON em vez de vídeo ($crypto)"
        HlsSegmentBodyKind.TEXT -> "$where retornou texto em vez de vídeo ($crypto)"
        HlsSegmentBodyKind.PLAYLIST -> "$where retornou outra playlist em vez de vídeo"
        HlsSegmentBodyKind.FMP4_NO_INIT ->
            "$where em MP4 fragmentado sem a inicialização (EXT-X-MAP ausente)"
        HlsSegmentBodyKind.IMAGE_WRAPPED ->
            "$where disfarçado de imagem com conteúdo transformado ($crypto$breakNote)"
        HlsSegmentBodyKind.ZSTD ->
            "$where comprimido em zstd ($crypto$breakNote)"
        else -> error.message ?: "$where com conteúdo inesperado"
    }
}

/** VOD HLS: one muxed rendition, TS or fMP4, with optional identity AES-128 encryption. */
class DownloadHls(private val context: Context,private val store: DownloadStore) {
    data class ByteSpan(val start:Long,val length:Long) {
        init {require(start>=0 && length>0 && start<=Long.MAX_VALUE-length)}
        val end:Long get() = start+length-1
    }
    data class Segment(val url: String,val key: String?,val iv: String?,val sequence: Long,
        val byteSpan:ByteSpan?=null,
        // EXT-X-DISCONTINUITY immediately before this segment: timestamps and
        // MPEG-TS continuity counters may restart here.
        val discontinuityBefore:Boolean=false,
        // EXT-X-MAP in force for this segment; may change mid-playlist
        // (period/resolution switch). Null means no init segment.
        val init:String?=null,val initByteSpan:ByteSpan?=null,
        // Incremented at every EXT-X-KEY: a redeclaration with the same
        // URI may serve rotated key bytes, so the key cache is keyed by
        // epoch + URI, never by URI alone.
        val keyEpoch:Int=0,
        // EXTINF of this segment; part of the structural identity used
        // to renew expired segment URIs without losing progress.
        val durationSeconds:Double=0.0)
    data class Playlist(val segments: List<Segment>,val init: String?,val duration: Double,val initByteSpan:ByteSpan?=null) {
        /** Staged parts: one per segment plus one per init (re)introduction. */
        val partCount:Int get() {
            var parts=segments.size; var previous:Pair<String?,ByteSpan?>?=null
            for(segment in segments) {
                val current=segment.init to segment.initByteSpan
                if(segment.init!=null && current!=previous) parts++
                previous=current
            }
            return parts
        }
    }
    companion object {
        fun attributes(line: String): Map<String,String> = Regex("([A-Za-z0-9-]+)\\s*=\\s*(\"[^\"]*\"|[^,]*)").findAll(line.substringAfter(':')).associate {it.groupValues[1].uppercase(java.util.Locale.ROOT) to it.groupValues[2].trim().trim('"')}

        /** Playlist body as text. Some CDNs gzip the playlist even though
         * identity encoding was requested; detect by magic bytes (the
         * Content-Encoding header is not always forwarded) and keep the
         * same 2 MiB ceiling on the decompressed text. A UTF-8 BOM is
         * stripped by [parse]/discovery, not here, so master text keeps
         * working through the same path. */
        fun decodePlaylistText(bytes: ByteArray): String {
            val gzipped=bytes.size>=2 && bytes[0]==0x1f.toByte() && bytes[1]==0x8b.toByte()
            if(!gzipped) return String(bytes,Charsets.UTF_8)
            val limit=2*1024*1024
            val out=java.io.ByteArrayOutputStream()
            try {
                java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes)).use { input ->
                    val buffer=ByteArray(64*1024)
                    while(true) {
                        val n=input.read(buffer); if(n<0) break
                        require(out.size()+n<=limit) {"Playlist HLS excede o limite seguro"}
                        out.write(buffer,0,n)
                    }
                }
            } catch(error: java.io.IOException) {
                throw IllegalArgumentException("Playlist HLS comprimida inválida",error)
            }
            return String(out.toByteArray(),Charsets.UTF_8)
        }
        /** RFC 8216: choose the default audio rendition of the selected group. */
        fun audioRenditionUrl(master: String, masterUrl: String, group: String): String? {
            val matches=master.lineSequence().map(String::trim)
                .filter {it.startsWith("#EXT-X-MEDIA:",true)}
                .map(::attributes).filter {
                    it["TYPE"]?.equals("AUDIO",true)==true && it["GROUP-ID"]==group &&
                        !it["URI"].isNullOrBlank()
                }.toList()
            val chosen=matches.firstOrNull {it["DEFAULT"]?.equals("YES",true)==true}
                ?: matches.firstOrNull() ?: return null
            val resolved=runCatching {URL(URL(masterUrl),chosen.getValue("URI")).toString()}.getOrNull()
                ?: return null
            return resolved.takeIf {runCatching {DownloadHttp.validateUrl(it)}.isSuccess}
        }

        fun parseByteSpan(value:String,previous:ByteSpan?,sameResource:Boolean):ByteSpan {
            val parts=value.trim().split('@')
            require(parts.size in 1..2) {"Faixa HLS inválida"}
            val bytes=parts[0].toLongOrNull()?.takeIf{it>0}
                ?: throw IllegalArgumentException("Faixa HLS inválida")
            val start=if(parts.size==2) parts[1].toLongOrNull()
                else if(sameResource) previous?.end?.plus(1) else null
            require(start!=null && start>=0 && start<=Long.MAX_VALUE-bytes) {
                "Playlist HLS não informa deslocamento de faixa seguro"
            }
            return ByteSpan(start,bytes)
        }

        fun parse(text: String,url: String): Playlist {
            // Tolerate a UTF-8 BOM and leading blank lines from real encoders.
            val clean=text.trimStart('\uFEFF',' ','\t','\r','\n')
            require(clean.startsWith("#EXTM3U")) {"Playlist HLS inválida"}
            // A finished VOD may omit EXT-X-ENDLIST when it declares
            // PLAYLIST-TYPE:VOD. Without either marker the playlist may
            // still grow (live/event), so refuse rather than publish a
            // truncated file as complete.
            val declaredVod=clean.lineSequence().map {it.trim()}.any {
                it.startsWith("#EXT-X-PLAYLIST-TYPE:",true) &&
                    it.substringAfter(':').trim().equals("VOD",true)
            }
            require(clean.contains("#EXT-X-ENDLIST") || declaredVod) {
                "Transmissões ao vivo ainda não são suportadas para download"
            }
            var key: String?=null; var iv: String?=null; var seq=0L; var keyEpoch=0
            var init:String?=null; var initSpan:ByteSpan?=null
            var firstInit:String?=null; var firstInitSpan:ByteSpan?=null
            var discontinuity=false; var gap=false; var ended=false
            var pendingRange:String?=null
            var pendingDuration=0.0
            var previousSpan:ByteSpan?=null;var previousUri:String?=null
            val segments=mutableListOf<Segment>(); var duration=0.0
            clean.lineSequence().map {it.trim()}.filter {it.isNotBlank()}.forEach { line ->
                // Nothing after ENDLIST belongs to this playlist.
                if(ended) return@forEach
                // Tag names are matched case-insensitively (and with a
                // stray space before ':'): a lowercase #ext-x-key from a
                // real packager must not be silently ignored, or the
                // encrypted segment downloads raw and dies as unknown
                // binary exactly where encryption starts.
                val tag=line.uppercase(java.util.Locale.ROOT).replace(" :",":")
                when {
                    tag=="#EXT-X-ENDLIST" -> ended=true
                    tag.startsWith("#EXTINF:") -> {val seconds=line.substringAfter(':').substringBefore(',').toDoubleOrNull();require(seconds!=null && seconds.isFinite() && seconds>=0) {"Duração de segmento HLS inválida"};duration+=seconds;pendingDuration=seconds}
                    tag.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                        // RFC 8216: only before the first segment. A
                        // stitcher repeating the ad playlist header after
                        // a discontinuity must not reset the sequence
                        // (and with it every implicit IV) mid-playlist.
                        if(segments.isEmpty())
                            seq=(line.substringAfter(':').trim().toLongOrNull() ?: throw IllegalArgumentException("Sequência de mídia HLS inválida")).also {require(it>=0) {"Sequência de mídia HLS inválida"}}
                    }
                    tag.startsWith("#EXT-X-KEY:") -> {
                        val a=attributes(line)
                        val method=a["METHOD"]?.uppercase(java.util.Locale.ROOT)
                        require(method in setOf("NONE","AES-128") &&
                            a["KEYFORMAT"].let {it==null || it.equals("identity",true)} &&
                            a["KEYFORMATVERSIONS"].let {it==null || it=="1"}) {"Vídeo com proteção DRM não é suportado"}
                        keyEpoch++
                        if(method=="NONE") {key=null; iv=null}
                        else {key=URL(URL(url),a["URI"] ?: error("Chave HLS ausente")).toString(); iv=a["IV"]?.trim()}
                    }
                    tag.startsWith("#EXT-X-BYTERANGE:") -> {
                        pendingRange=line.substringAfter(':').trim()
                    }
                    tag.startsWith("#EXT-X-MAP:") -> {
                        val a=attributes(line)
                        // EXT-X-MAP may legally follow EXT-X-KEY (common in
                        // fMP4+AES-128): the init segment itself is not
                        // encrypted by the segment key, so accept the order
                        // and fetch the init in the clear as before.
                        // A changed init (new period/resolution) is written
                        // again before the next segment instead of refusing
                        // the whole playlist.
                        init=URL(URL(url),a["URI"] ?: error("Inicialização ausente")).toString()
                        // RFC 8216: a MAP byte range without '@' starts at 0.
                        initSpan=a["BYTERANGE"]?.let{parseByteSpan(if('@' in it)it else "$it@0",null,false)}
                        if(firstInit==null) {firstInit=init;firstInitSpan=initSpan}
                    }
                    // Exact tag only: EXT-X-DISCONTINUITY-SEQUENCE is a
                    // numbering declaration, not a timeline break.
                    tag=="#EXT-X-DISCONTINUITY" -> discontinuity=true
                    tag.startsWith("#EXT-X-SKIP") -> require(false) {
                        "Playlist HLS parcial (EXT-X-SKIP) não é suportada: os segmentos omitidos não podem ser recuperados desta lista"
                    }
                    tag=="#EXT-X-GAP" -> gap=true
                    line.isNotBlank() && !line.startsWith('#') -> {
                        require(!gap) {
                            "Playlist HLS com segmento ausente (EXT-X-GAP) não pode ser baixada completa"
                        }
                        require(segments.size<20000)
                        val resolved=URL(URL(url),line).toString()
                        val span=pendingRange?.let {
                            parseByteSpan(it,previousSpan,previousUri==resolved)
                        }
                        segments+=Segment(resolved,key,iv,seq++,span,discontinuity,init,initSpan,keyEpoch,pendingDuration)
                        discontinuity=false
                        pendingRange=null;pendingDuration=0.0
                        previousSpan=span;previousUri=resolved
                    }
                }
            }
            require(segments.isNotEmpty() && pendingRange==null) {
                "Playlist HLS sem segmentos completos para download"
            }
            return Playlist(segments,firstInit,duration,firstInitSpan)
        }
    }
    internal suspend fun receive(id: String,url: String,headers: Map<String,String>,target: DownloadTransferFile,
        limiter: DownloadChunkPacer,cookieProvider:DownloadCookieProvider?=null,
        browserProfileBound:Boolean=false, outputFormat: StreamOutputFormat = StreamOutputFormat.MP4,
        mobileGuard: MobileFileSizeGuard? = null,
        transferProxy: DownloadTransferProxy? = null,
        // Variant picked in the selector when [url] is its master and the
        // audio is a separate rendition; null keeps bandwidth selection.
        preferredVariantUrl: String? = null,
        // Master this variant came from (package items): enables the
        // lower-variant fallback even though the job URL is the variant.
        hlsMasterUrl: String? = null,
    ): Boolean {
        val useOkHttp = DownloadAdvancedPreferences(context).enabled(AdvancedDownloadFlag.OKHTTP)
        // Effective playlist URL after redirects. The AES-key policy follows
        // this, not the originally requested URL: an HTTP link that
        // redirects to HTTPS must not then fetch its key over HTTP.
        // Media segments/init/variants may be cleartext (owner decision).
        var manifest=url
        val jobCookieJar = DownloadCookieJar()
        val statePoller = DownloadStatePoller(
            checkState = { store.get(id)?.state == "DOWNLOADING" },
            elapsedMillis = android.os.SystemClock::elapsedRealtime,
        )
        val pendingPoller = DownloadStatePoller(
            checkState = { store.get(id)?.state in DownloadState.pending },
            elapsedMillis = android.os.SystemClock::elapsedRealtime,
        )
        suspend fun fetch(
            link: String,
            max: Int,
            span: ByteSpan? = null,
            onEffectiveUrl: ((String) -> Unit)? = null,
            sensitiveResource: Boolean = false,
            resourceLabel: String = "a playlist HLS",
            conservative: Boolean = false,
            attempt: Int = if (conservative) 1 else 0,
        ): ByteArray = withContext(Dispatchers.IO) {
            if (sensitiveResource) DownloadHttp.validateSensitiveResourceUrl(manifest, link)
            else if (link != url) DownloadNetworkPolicy.validateManifestResourceUrl(manifest, link)
            val c=DownloadHttp.connect(link,hlsAttemptHeaders(headers,attempt),span?.start ?: 0L,null,
                end=span?.end,credentialOrigin=url,
                // Owner decision (2026-12-20): HTTPS playlist may fetch
                // HTTP segments/variants/init, redirect downgrade included.
                // Sensitive resources (AES key) never downgrade.
                allowMediaHttpDowngrade=!sensitiveResource,
                redirectCookieProvider=effectiveDownloadCookieProvider(cookieProvider,browserProfileBound),
                useOkHttp=useOkHttp,browserProfileBound=browserProfileBound,transferProxy=transferProxy,
                cookieJar=jobCookieJar,allowCdnHeaders=attempt<2)
            try {
                val status = c.responseCode
                throwIfRetryableDownloadHttpStatus(status) { c.getHeaderField("Retry-After") }
                requireAdaptiveHttpStatus(status, if(span==null)200 else 206, resourceLabel)
                if(span!=null) {
                    val returned=DownloadHttp.range(c.getHeaderField("Content-Range"))
                    require(returned!=null && returned.start==span.start &&
                        returned.end==span.end && span.length<=max) {
                        "Servidor não retornou a faixa HLS correta"
                    }
                }
                BoundedAdaptiveWireBody(hlsDecodeContentEncoding(c.inputStream, c.getHeaderField("Content-Encoding")), span?.length).use { input ->
                    val out=java.io.ByteArrayOutputStream(); val buffer=ByteArray(64*1024)
                    while(true) { currentCoroutineContext().ensureActive(); if(!pendingPoller.isDownloading()) throw Paused()
                        val n=input.read(buffer,0,limiter.readSize(buffer.size)); if(n<0)break; limiter.consume(n); require(out.size().toLong()+n<=max) {"Parte da playlist excede o limite seguro"}; out.write(buffer,0,n) }
                    val result=out.toByteArray()
                    checkHlsResponseBody(result.size.toLong(), c.contentLengthLong, span?.length)
                    onEffectiveUrl?.invoke(c.url.toString())
                    result
                }
            } finally {c.disconnect()}
        }
        // Resolve master -> variant -> media playlist. Reused for the
        // first fetch and for mid-download renewal when segment URIs
        // expire: a fresh playlist with the same structure brings fresh
        // signed URIs for the remaining segments.
        var renewalsSoFar = 0
        // Other qualities from the same master, best first. The old
        // stable app completed this episode at a lower variant while the
        // top variant dies mid-playlist, so a compatible lower variant
        // is a real recovery path, not a silent quality change: it only
        // engages after the chosen variant's segment failed every shape
        // and a fresh playlist of it brought no new URI.
        var alternativeVariants: List<String> = emptyList()
        suspend fun resolveMediaPlaylist(
            forced: String?,
        ): Pair<Playlist?, String>? {
            var text = decodePlaylistText(fetch(url, 2 * 1024 * 1024, onEffectiveUrl = { manifest = it }))
            require(forced.isNullOrBlank() || text.contains("#EXT-X-STREAM-INF:")) {
                "O link HLS não traz mais o áudio separado. Capture o vídeo novamente."
            }
            var forcedVariant = forced
            var depth = 0
            while (text.contains("#EXT-X-STREAM-INF:")) {
                require(depth++ < 4) { "Playlists aninhadas demais" }
                val chosen = HlsAssemblyPlan.chooseVariant(text, manifest, forcedVariant)
                if (renewalsSoFar == 0) alternativeVariants =
                    HlsAssemblyPlan.variants(text, manifest)
                        .filter { it.audioGroup == null && it.url != chosen.url &&
                            (chosen.bandwidth <= 0 || it.bandwidth in 1 until chosen.bandwidth) }
                        .sortedByDescending { it.bandwidth }.map { it.url }
                forcedVariant = null
                val tracks = HlsAssemblyPlan.externalTracks(text, manifest, chosen)
                require(chosen.audioGroup == null ||
                    tracks.any { it.type == StreamTrackType.AUDIO } ||
                    HlsAssemblyPlan.hasInBandAudio(text, chosen)) {
                    "A faixa de áudio separada não foi encontrada neste link HLS."
                }
                if (tracks.isNotEmpty()) {
                    // Separate renditions: only the first resolution may
                    // take the split path; a renewal that suddenly gains
                    // separate tracks is not the same download.
                    return if (forced == preferredVariantUrl && renewalsSoFar == 0)
                        null to chosen.url else null
                }
                text = decodePlaylistText(fetch(chosen.url, 2 * 1024 * 1024, onEffectiveUrl = { manifest = it }))
            }
            return parse(text, manifest) to manifest
        }
        try {
            val first = resolveMediaPlaylist(preferredVariantUrl)
            if (first == null || first.first == null) {
                // Split path needs the master context again; re-resolve
                // the variant/tracks exactly as before.
                var text = decodePlaylistText(fetch(url, 2 * 1024 * 1024, onEffectiveUrl = { manifest = it }))
                var forcedVariant = preferredVariantUrl
                var depth = 0
                while (text.contains("#EXT-X-STREAM-INF:")) {
                    require(depth++ < 4) { "Playlists aninhadas demais" }
                    val chosen = HlsAssemblyPlan.chooseVariant(text, manifest, forcedVariant)
                    forcedVariant = null
                    val tracks = HlsAssemblyPlan.externalTracks(text, manifest, chosen)
                    if (tracks.isNotEmpty()) {
                        return receiveSplit(id, url, manifest, chosen, tracks, HlsAssemblyPlan.hasInBandAudio(text, chosen),
                            headers, target, limiter, cookieProvider, browserProfileBound, useOkHttp, outputFormat, mobileGuard, transferProxy)
                    }
                    text = decodePlaylistText(fetch(chosen.url, 2 * 1024 * 1024, onEffectiveUrl = { manifest = it }))
                }
                error("Playlist HLS inválida")
            }
            var playlist = first.first!!
            val payloadSize = mobileGuard?.let { knownAdaptivePayloadBytes(playlist.declaredPayloadParts()) }
            mobileGuard?.check(payloadSize, immediately = true)

            // Structural fingerprint: token rotation in segment URIs no
            // longer wipes committed progress. Migration from the old
            // whole-text fingerprint adopts the new one without resetting
            // when count/duration/index still describe this playlist.
            val fingerprint = hlsStructuralFingerprint(playlist)
            var item = store.get(id) ?: return false
            val storedFingerprint = item.json.optString("hlsFingerprint")
            val adoptLegacy = storedFingerprint.isNotEmpty() &&
                storedFingerprint != fingerprint &&
                item.json.optInt("hlsCount") == playlist.segments.size &&
                kotlin.math.abs(item.json.optLong("hlsDurationUs") -
                    (playlist.duration * 1_000_000.0).toLong()) <= 2_000_000L &&
                item.json.optInt("hlsIndex") in 0..playlist.segments.size &&
                item.bytes <= target.size()
            if (item.bytes > target.size() ||
                (storedFingerprint != fingerprint && !adoptLegacy)) {
                target.open().use { it.setLength(0); it.sync() }
                item = store.mutate(id) { it.put("bytes", 0).put("hlsIndex", 0).put("generation", it.optLong("generation") + 1).put("hlsFingerprint", fingerprint).put("hlsEstimatedTotal", 0) }
            } else if (storedFingerprint != fingerprint) {
                item = store.mutate(id) { it.put("hlsFingerprint", fingerprint) }
            }
            var extension=if(playlist.init==null) "ts" else "mp4"
            var tsIntegrity=if(extension=="ts") DownloadTsSegmentIntegrity() else null
            val base=item.name.substringBeforeLast('.',item.name)
            store.mutate(id) {
                it.remove(ADAPTIVE_OUTPUT_FORMAT)
                it.put("hls",true).put("mime",if(extension=="ts") "video/mp2t" else "video/mp4").put("total",-1).put("hlsCount",playlist.segments.size)
                it.put("hlsDurationUs",(playlist.duration*1_000_000.0).toLong())
                it.put("name","$base.$extension")
                if(it.optLong("episodeId")==0L) it.put("virtualUri","content://${context.packageName}.downloads/$id/${Uri.encode("$base.$extension")}")
            }
            // Playlist detection may change .mp4 to .ts (or vice versa).
            // Keep the visible My Files entry in sync with the selected extension.
            runCatching { target.syncName() }
            DownloadCaptureGuard.approveHls(context,store,id,playlist.duration)
            var count=item.bytes; var index=item.json.optInt("hlsIndex")
            var persistedCount=count; var persistedIndex=index
            var lastPersistedAt=android.os.SystemClock.elapsedRealtime()
            fun persistProgress(out: DownloadRandomFile, speed: Long, force: Boolean) {
                val now=android.os.SystemClock.elapsedRealtime()
                DownloadLiveProgress.publish(id,count,speed)
                if(!force && index<playlist.segments.size &&
                    now-lastPersistedAt<DOWNLOAD_PROGRESS_PERSIST_MILLIS) return
                out.sync(metadata=false)
                // Coalesced flush can land after pause + link renewal; never
                // write this attempt's progress into a renewed/queued row.
                store.mutate(id){
                    if(it.optLong("generation")==item.generation &&
                        it.optString("state") in setOf("DOWNLOADING","PAUSED")) {
                        it.put("bytes",count).put("hlsIndex",index).put("speed",speed)
                        if(index>=3) it.put("hlsEstimatedTotal",(count.toDouble()*playlist.segments.size/index).toLong())
                    }
                }
                persistedCount=count; persistedIndex=index; lastPersistedAt=now
            }
            val keys=mutableMapOf<String,ByteArray>()
            // Init already committed before the resume point. A legacy job
            // paused after writing only the first init (index 0, bytes > 0)
            // must not write it twice; new jobs commit init+segment together.
            var writtenInit:Pair<String?,ByteSpan?>?=
                if(index in 1..playlist.segments.size) playlist.segments[index-1].let {it.init to it.initByteSpan}
                else if(count>0L) playlist.segments.firstOrNull()?.let {it.init to it.initByteSpan}
                else null
            var renewedAtIndex = -1
            target.open().use { out ->
                out.setLength(count); out.seek(count)
                while(index<playlist.segments.size) {
                    currentCoroutineContext().ensureActive()
                    if(store.get(id)?.state!="DOWNLOADING") {
                        if(count>persistedCount || index>persistedIndex)
                            runCatching { persistProgress(out,0L,force=true) }
                        return false
                    }
                    val start=android.os.SystemClock.elapsedRealtime();val segment=playlist.segments[index]
                    // Stream each HLS segment directly to the public target. An
                    // interrupted or corrupt segment is truncated back to the
                    // last committed boundary; no full segment is cached in app data.
                    val segmentStart=count
                    mobileGuard?.check(payloadSize, immediately = true)
                    var received=0L
                    // Recovery shapes for this segment (see
                    // hlsSegmentAttempts): not only the first segment.
                    // A CDN can serve the first segments and then answer
                    // unknown binary/block pages, rotate the key under
                    // the same URI, or start encryption mid-playlist
                    // with a nonstandard IV; each shape is judged by the
                    // same body classifier before anything commits.
                    val previousSegment=playlist.segments.getOrNull(index-1)
                    val attempts=hlsSegmentAttempts(
                        segment.key!=null, segment.iv!=null, segment.sequence, index,
                        hasPreviousKey=previousSegment?.key!=null)
                    var attemptIndex=0
                    var renewedSegment=false
                    while(true) {
                    val plan=attempts[attemptIndex]
                    val attempt=plan.headerAttempt
                    val conservative=attempt>0
                    try {
                        if(segment.discontinuityBefore) tsIntegrity?.discontinuity()
                        // Changed EXT-X-MAP: write the new init immediately
                        // before its first segment. It commits (or truncates
                        // on failure) together with that segment, so resume
                        // never duplicates or loses it.
                        val segmentInit=segment.init to segment.initByteSpan
                        if(segment.init!=null && segmentInit!=writtenInit) {
                            mobileGuard?.check(payloadSize, immediately = true)
                            val initBytes=fetch(segment.init,16*1024*1024,segment.initByteSpan,resourceLabel="a inicialização HLS",conservative=conservative,attempt=attempt)
                            out.write(initBytes)
                        }
                        // A key rotated under the same URI (or fetched
                        // under a refused header shape) must not poison
                        // the recovery attempts: refetch it fresh. The
                        // cache is keyed by key epoch + URI, so a plain
                        // EXT-X-KEY redeclaration already refetches.
                        val keyUrl=when {
                            plan.plaintext -> null
                            plan.previousKey -> previousSegment?.key
                            else -> segment.key
                        }
                        val keyCacheId=keyUrl?.let {
                            "${if(plan.previousKey) previousSegment?.keyEpoch else segment.keyEpoch}\n$it"
                        }
                        if(plan.freshKey && keyCacheId!=null) keys.remove(keyCacheId)
                        val cipher=if(keyUrl!=null && keyCacheId!=null) {
                            val key=keys[keyCacheId] ?: fetch(keyUrl,16,sensitiveResource=true,resourceLabel="a chave HLS",conservative=conservative,attempt=attempt).also {require(it.size==16) {"Chave HLS inválida"};keys[keyCacheId]=it}
                            segmentCipher(segment, key, plan.ivMode, index)
                        } else null
                        val span=segment.byteSpan
                        DownloadNetworkPolicy.validateManifestResourceUrl(manifest, segment.url)
                        val c=DownloadHttp.connect(segment.url,hlsAttemptHeaders(headers,attempt),span?.start ?: 0L,null,
                            end=span?.end,credentialOrigin=url,
                            allowMediaHttpDowngrade=true, // segment: cleartext allowed, see policy
                            redirectCookieProvider=effectiveDownloadCookieProvider(cookieProvider,browserProfileBound),
                            browserProfileBound=browserProfileBound,useOkHttp=useOkHttp,transferProxy=transferProxy,
                            cookieJar=jobCookieJar,allowCdnHeaders=attempt<2)
                        try {
                            val status = c.responseCode
                            throwIfRetryableDownloadHttpStatus(status) { c.getHeaderField("Retry-After") }
                            requireAdaptiveHttpStatus(status, if(span==null)200 else 206, "um segmento HLS")
                            if(span!=null) {
                                val actual=DownloadHttp.range(c.getHeaderField("Content-Range"))
                                require(actual!=null && actual.start==span.start && actual.end==span.end) {
                                    "O servidor retornou uma faixa HLS incorreta"
                                }
                            }
                            val counting = BoundedAdaptiveWireBody(c.inputStream, span?.length)
                            // Content-Encoding is the outer layer: decode
                            // before AES, or compressed ciphertext dies as
                            // unknown binary.
                            val decoded = hlsDecodeContentEncoding(counting,
                                c.getHeaderField("Content-Encoding"))
                            val rawInput = if(cipher==null) decoded
                                else javax.crypto.CipherInputStream(decoded,cipher)
                            // Judge the body by its first bytes, not only by
                            // the playlist: fMP4 without EXT-X-MAP, a gzip
                            // body despite identity encoding, junk before
                            // the first TS sync byte and HTML/JSON block
                            // pages served with HTTP 200 all used to die as
                            // one indistinguishable "MPEG-TS inválido".
                            var segmentFmp4=false
                            // Wrong-IV CBC decrypts cleanly from byte 16,
                            // so a displaced sync on an encrypted segment
                            // is a wrong IV in disguise: while recovery
                            // shapes remain it must fail and try the next
                            // IV, not silently drop the first packet. On
                            // the last shape it is accepted as before. A
                            // byte-range continuation legitimately starts
                            // mid-packet, so its prefix is never dropped.
                            val sniffed = sniffHlsSegmentStream(rawInput,
                                expectTs = tsIntegrity!=null,
                                displacedSyncIsFailure = cipher!=null && span==null &&
                                    attemptIndex<attempts.lastIndex,
                                keepDisplacedPrefix = span!=null) {
                                segmentFmp4=true
                            }
                            if(segmentFmp4) {
                                if(index>0 || count>0L) throw IOException(
                                    "Segmento HLS mudou para MP4 no meio da playlist; " +
                                        "capture o vídeo novamente")
                                // Valid media in the other container: switch
                                // the output instead of refusing the download.
                                tsIntegrity=null
                                extension="mp4"
                                store.mutate(id) {
                                    it.put("mime","video/mp4").put("name","$base.mp4")
                                    if(it.optLong("episodeId")==0L)
                                        it.put("virtualUri","content://${context.packageName}.downloads/$id/${Uri.encode("$base.mp4")}")
                                }
                                runCatching { target.syncName() }
                            }
                            sniffed.use { input ->
                                val buffer=ByteArray(512*1024)
                                var segmentBytes=0L
                                while(true) {
                                    currentCoroutineContext().ensureActive()
                                    if(!statePoller.isDownloading()) throw Paused()
                                    mobileGuard?.check(payloadSize)
                                    val n=input.read(buffer,0,limiter.readSize(buffer.size))
                                    if(n<0)break
                                    limiter.consume(n)
                                    segmentBytes+=n
                                    // Cap decompressed bytes too: a gzip body
                                    // must not expand past the segment ceiling.
                                    require(counting.received<=1024L*1024*1024 &&
                                        segmentBytes<=1024L*1024*1024) {"Segmento excede o limite seguro"}
                                    tsIntegrity?.accept(buffer,0,n)
                                    out.write(buffer,0,n)
                                }
                            }
                            received = counting.received
                            checkHlsResponseBody(received, c.contentLengthLong,
                                if (c.getHeaderField("Content-Encoding").isNullOrBlank()) span?.length else null)
                            tsIntegrity?.finishSegment(allowPartialPacket = span!=null)
                            count=out.filePointer
                            writtenInit=segment.init to segment.initByteSpan
                            index++
                        } finally {c.disconnect()}
                        break
                    } catch(error:Exception) {
                        out.setLength(segmentStart);out.seek(segmentStart);out.sync()
                        if(attemptIndex<attempts.lastIndex && error !is Paused &&
                            hlsSegmentRetryWorthTrying(error, index, count) &&
                            store.get(id)?.state=="DOWNLOADING") {
                            attemptIndex++
                            // Only the very first segment may forget the
                            // validator state; mid-playlist the completed
                            // segments (and a partial packet carried from
                            // a byte-range) must survive the retry. A
                            // classified body failure happens at the sniff,
                            // before any byte of this segment is accepted.
                            if(index==0) tsIntegrity?.reset()
                            continue
                        }
                        // Playlist renewal: signed segment URIs expire
                        // mid-download (preview segments clear, then the
                        // token dies and the CDN answers unknown binary
                        // or 401/403/404/410). Re-fetch the playlist and,
                        // only if it is structurally the same timeline,
                        // continue from this index with fresh URIs. The
                        // committed segments are never touched.
                        val renewalWorthTrying = renewalsSoFar < 3 &&
                            renewedAtIndex != index && error !is Paused &&
                            store.get(id)?.state == "DOWNLOADING" &&
                            (error is HlsSegmentBodyFailure ||
                                (error is DownloadPermanentHttpFailure &&
                                    error.status in setOf(401, 403, 404, 410)))
                        if (renewalWorthTrying) {
                            val fresh = runCatching {
                                resolveMediaPlaylist(preferredVariantUrl)?.first
                            }.getOrNull()
                            var renewed = fresh
                            if (alternativeVariants.isEmpty() && !hlsMasterUrl.isNullOrBlank()) {
                                // Package item: job URL is the variant, so
                                // alternatives were never populated. Fetch
                                // the persisted master now and take only
                                // strictly lower muxed variants.
                                alternativeVariants = runCatching {
                                    val masterText = decodePlaylistText(
                                        fetch(hlsMasterUrl, 2 * 1024 * 1024))
                                    val all = HlsAssemblyPlan.variants(masterText, hlsMasterUrl)
                                    val current = all.firstOrNull {
                                        it.url == url || it.url.substringBefore('?') ==
                                            url.substringBefore('?')
                                    }
                                    all.filter { it.audioGroup == null && it.url != url &&
                                        (current == null || current.bandwidth <= 0 ||
                                            it.bandwidth in 1 until current.bandwidth) }
                                        .sortedByDescending { it.bandwidth }
                                        .map { it.url }
                                }.getOrDefault(emptyList())
                            }
                            if ((renewed == null || !hlsRenewalCompatible(playlist, renewed) ||
                                    (renewed.segments[index].url == segment.url &&
                                        renewed.segments[index].key == segment.key)) &&
                                alternativeVariants.isNotEmpty()) {
                                // Same-variant renewal brought nothing new:
                                // try the next quality of the same master.
                                for (variantUrl in alternativeVariants) {
                                    val candidate = runCatching {
                                        parse(decodePlaylistText(fetch(variantUrl, 2 * 1024 * 1024,
                                            onEffectiveUrl = { manifest = it })), manifest)
                                    }.getOrNull()
                                    if (candidate != null &&
                                        hlsRenewalCompatible(playlist, candidate)) {
                                        renewed = candidate
                                        alternativeVariants =
                                            alternativeVariants - variantUrl
                                        tsIntegrity?.discontinuity()
                                        break
                                    }
                                }
                            }
                            if (renewed != null && hlsRenewalCompatible(playlist, renewed) &&
                                (renewed.segments[index].url != segment.url ||
                                    renewed.segments[index].key != segment.key)) {
                                val fresh = renewed
                                playlist = fresh
                                keys.clear()
                                writtenInit = if (index > 0)
                                    playlist.segments[index - 1].let { it.init to it.initByteSpan }
                                else writtenInit
                                renewalsSoFar++
                                renewedAtIndex = index
                                renewedSegment = true
                                break
                            }
                        }
                        // A job created before package headers existed has
                        // no page Referer saved and cannot invent one: name
                        // the actionable fix instead of repeating the same
                        // block page until the retry cap.
                        if(error is HlsSegmentBodyFailure &&
                            error.kind in setOf(HlsSegmentBodyKind.HTML,
                                HlsSegmentBodyKind.JSON,HlsSegmentBodyKind.TEXT) &&
                            headers.keys.none { it.equals("Referer",true) }) {
                            if(count>persistedCount || index>persistedIndex)
                                runCatching { persistProgress(out,0L,force=true) }
                            throw IOException(error.message +
                                ". Este item foi criado sem a página de origem; " +
                                "remova e adicione de novo pelo Download Inteligente " +
                                "ou use Atualizar link")
                        }
                        // Completed segments before this one must survive a
                        // pause/failure even inside the coalescing window.
                        if(count>persistedCount || index>persistedIndex)
                            runCatching { persistProgress(out,0L,force=true) }
                        if(error is HlsSegmentBodyFailure) throw IOException(
                            hlsSegmentFailureMessage(error, index,
                                playlist.segments.size, segment.key!=null,
                                segment.iv!=null, segment.discontinuityBefore,
                                keyRedeclared=previousSegment!=null &&
                                    segment.keyEpoch!=previousSegment.keyEpoch) +
                                (error.detail?.let { " ($it)" } ?: ""), error)
                        throw error
                    }
                    }
                    if (renewedSegment) continue
                    val speed=received*1000L/(android.os.SystemClock.elapsedRealtime()-start).coerceAtLeast(1)
                    persistProgress(out,speed,force=false)
                }
                if(count>persistedCount || index>persistedIndex)
                    persistProgress(out,0L,force=true)
                out.sync()
            }
            store.mutate(id){it.put("total",count).put("speed",0)}
            return true
        } catch(_: Paused) {return false}
    }
    private suspend fun receiveSplit(
        id: String, origin: String, masterManifest: String, variant: HlsVariant, tracks: List<HlsExternalTrack>,
        hasInBandAudio: Boolean, headers: Map<String, String>, target: DownloadTransferFile,
        pacer: DownloadChunkPacer, cookies: DownloadCookieProvider?, profileBound: Boolean,
        useOkHttp: Boolean, outputFormat: StreamOutputFormat, mobileGuard: MobileFileSizeGuard?,
        transferProxy: DownloadTransferProxy?,
    ): Boolean = withContext(Dispatchers.IO) {
        val assembly = AdaptiveStreamAssembly(context, store, id, target, outputFormat, hls = true)
        try {
            val fetcher = AdaptiveStreamFetcher(assembly, origin, headers, cookies, profileBound,
                allowMediaHttpDowngrade = true, // split tracks: cleartext segments allowed, key stays sensitive
                useOkHttp = useOkHttp, pacer = pacer, transferProxy = transferProxy)
            suspend fun playlist(url: String): Pair<Playlist, String> {
                val buffer = java.io.ByteArrayOutputStream()
                val effectiveUrl = fetcher.read(url, buffer, 2L * 1024 * 1024, manifestUrl = masterManifest, resourceLabel = "a playlist HLS")
                val text = decodePlaylistText(buffer.toByteArray())
                require(!text.contains("#EXT-X-STREAM-INF:")) {
                    "Playlists aninhadas com faixas separadas não são suportadas."
                }
                return parse(text, effectiveUrl) to effectiveUrl
            }
            val (media, mediaManifest) = playlist(variant.url)
            val renditions = tracks.map { track ->
                val (parsed, effective) = playlist(track.url)
                Triple(track, parsed, effective)
            }
            val playlists = listOf(media) + renditions.map { it.second }
            val size = mobileGuard?.let { knownAdaptivePayloadBytes(sequence {
                playlists.forEach { yieldAll(it.declaredPayloadParts()) }
            }) }
            mobileGuard?.check(size, immediately = true)
            if (mobileGuard != null) fetcher.beforeMediaBody = { immediate -> mobileGuard.check(size, immediate) }
            // Fingerprint all selected rendition resources without storing their
            // signed URLs in the queue record. A refreshed link cannot reuse old bytes.
            val identity = MessageDigest.getInstance("SHA-256")
            fun addIdentity(value: Any?) {
                identity.update(value.toString().toByteArray(Charsets.UTF_8))
                identity.update(0.toByte())
            }
            fun appendPlaylistIdentity(value: Playlist) {
                addIdentity(value.duration)
                addIdentity(value.init.orEmpty())
                addIdentity(value.initByteSpan?.start ?: -1)
                addIdentity(value.initByteSpan?.length ?: -1)
                value.segments.forEach { segment ->
                    addIdentity(segment.init.orEmpty())
                    addIdentity(segment.initByteSpan?.start ?: -1)
                    addIdentity(segment.initByteSpan?.length ?: -1)
                    addIdentity(segment.discontinuityBefore)
                    addIdentity(segment.url)
                    addIdentity(segment.key.orEmpty())
                    addIdentity(segment.iv.orEmpty())
                    addIdentity(segment.sequence)
                    addIdentity(segment.byteSpan?.start ?: -1)
                    addIdentity(segment.byteSpan?.length ?: -1)
                }
            }
            addIdentity(variant.url)
            addIdentity(hasInBandAudio)
            appendPlaylistIdentity(media)
            renditions.forEach { (track, value, _) ->
                addIdentity(track.type.name)
                addIdentity(track.language.orEmpty())
                addIdentity(track.title.orEmpty())
                addIdentity(track.defaultTrack)
                appendPlaylistIdentity(value)
            }
            val fingerprint = identity.digest().joinToString("") { "%02x".format(it) }
            val partCounts = playlists.map { it.partCount }
            assembly.assemble(media.duration, fingerprint, partCounts) { _, checkpoint ->
                val main = stageRendition(fetcher, media, mediaManifest, checkpoint, 0, StreamTrackType.VIDEO)
                listOf(main.copy(requireEmbeddedAudio = hasInBandAudio)) +
                    renditions.mapIndexed { index, (track, parts, effective) ->
                        stageRendition(fetcher, parts, effective, checkpoint, index + 1, track.type)
                            .copy(language = track.language, title = track.title, defaultTrack = track.defaultTrack)
                    }
            }
        } catch (_: AdaptiveTransferPaused) {
            false
        }
    }

    private fun Playlist.declaredPayloadParts(): Sequence<Long?> = sequence {
        var previous:Pair<String?,ByteSpan?>?=null
        for (segment in segments) {
            val current=segment.init to segment.initByteSpan
            if (segment.init != null && current != previous) yield(segment.initByteSpan?.length)
            previous=current
            yield(segment.byteSpan?.length)
        }
    }

    private suspend fun stageRendition(
        fetcher: AdaptiveStreamFetcher,
        playlist: Playlist,
        manifestUrl: String,
        assembly: AdaptiveStreamAssembly,
        trackIndex: Int,
        type: StreamTrackType,
    ): StreamMuxInput {
        if (type == StreamTrackType.SUBTITLE && playlist.init == null) {
            require(playlist.segments.size == 1 && playlist.segments[0].key == null) {
                "Esta legenda HLS segmentada precisa de uma linha do tempo que a montagem ainda não suporta."
            }
        }
        val keys = mutableMapOf<String, ByteArray>()
        // Ordered staged parts: an init part whenever EXT-X-MAP changes,
        // then the segment that needs it.
        val parts = buildList<Segment?> {
            var previous:Pair<String?,ByteSpan?>?=null
            for (segment in playlist.segments) {
                val current=segment.init to segment.initByteSpan
                if (segment.init != null && current != previous) add(null)
                previous=current
                add(segment)
            }
        }
        // Init part n belongs to the segment that follows it.
        val initForPart = parts.indices.map { partIndex ->
            if (parts[partIndex] != null) null
            else parts.drop(partIndex + 1).firstOrNull { it != null }
        }
        val file = assembly.stageTrack(trackIndex, parts.size) { partIndex, out ->
            val initSegment = initForPart[partIndex]
            if (initSegment != null) {
                fetcher.read(requireNotNull(initSegment.init), out, 16L * 1024 * 1024,
                    initSegment.initByteSpan, manifestUrl = manifestUrl, resourceLabel = "a inicialização HLS",
                    mediaBody = type != StreamTrackType.SUBTITLE)
            } else {
                val segment = requireNotNull(parts[partIndex])
                val cipher = segment.key?.let { keyUrl ->
                    // Epoch + URI: a redeclaration may rotate the bytes.
                    val cacheId = "${segment.keyEpoch}\n$keyUrl"
                    val key = keys[cacheId] ?: java.io.ByteArrayOutputStream(16).let { buffer ->
                        fetcher.read(keyUrl, buffer, 16, sensitiveResource = true, manifestUrl = manifestUrl, resourceLabel = "a chave HLS")
                        buffer.toByteArray().also { require(it.size == 16) { "Chave HLS inválida" }; keys[cacheId] = it }
                    }
                    segmentCipher(segment, key)
                }
                val limit = if (type == StreamTrackType.SUBTITLE) 2L * 1024 * 1024 else 1024L * 1024 * 1024
                fetcher.read(segment.url, out, limit, segment.byteSpan, cipher, manifestUrl = manifestUrl, resourceLabel = "um segmento HLS",
                    mediaBody = type != StreamTrackType.SUBTITLE)
            }
        }
        if (type == StreamTrackType.SUBTITLE && playlist.init == null) {
            require(!file.readText().contains("X-TIMESTAMP-MAP", ignoreCase = true)) {
                "O deslocamento desta legenda WebVTT não pode ser preservado na montagem."
            }
        }
        val demuxer = file.inputStream().use { input -> localStreamDemuxer(input.readNBytesCompat(4096), type) }
            ?: throw IllegalArgumentException("Formato de faixa HLS separado incompatível")
        return StreamMuxInput(file.absolutePath, demuxer, type)
    }

    private fun segmentCipher(
        segment: Segment,
        key: ByteArray,
        ivMode: HlsIvMode = HlsIvMode.DECLARED,
        index: Int = 0,
    ): Cipher {
        val iv = ByteArray(16)
        fun sequenceIv(value: Long) {
            for (i in 0..7) iv[15 - i] = (value ushr (8 * i)).toByte()
        }
        when {
            ivMode == HlsIvMode.ZERO -> Unit
            ivMode == HlsIvMode.SEQUENCE -> sequenceIv(segment.sequence)
            ivMode == HlsIvMode.INDEX -> sequenceIv(index.toLong())
            segment.iv != null -> {
                val hex = segment.iv.trim().removePrefix("0x").removePrefix("0X").padStart(32, '0')
                require(hex.length == 32 && hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                    "IV de chave HLS inválido"
                }
                for (i in iv.indices) iv[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            else -> sequenceIv(segment.sequence)
        }
        return Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        }
    }

    private class Paused: IOException()
}
