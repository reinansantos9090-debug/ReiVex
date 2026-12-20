package com.reivex.browser.downloads

import com.reivex.browser.proxy.DownloadTransferProxy

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.dash.manifest.RangedUri
import androidx.media3.exoplayer.dash.manifest.SegmentBase.SegmentTimelineElement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import org.xmlpull.v1.XmlPullParser

private const val MAX_DASH_SEGMENTS = 20_000

/** Finite, single-period DASH with locally staged tracks and an explicit stream-copy mux. */
@UnstableApi
internal class DownloadAdaptiveTransfer(private val context: Context, private val store: DownloadStore) {
    class Unsupported(message: String) : IllegalArgumentException(message)

    suspend fun receiveDash(
        id: String, url: String, target: DownloadTransferFile, requestHeaders: Map<String, String>,
        cookieProvider: DownloadCookieProvider, browserProfileBound: Boolean,
        outputFormat: StreamOutputFormat = StreamOutputFormat.MP4,
        pacer: DownloadChunkPacer? = null,
        mobileGuard: MobileFileSizeGuard? = null,
        transferProxy: DownloadTransferProxy? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        val assembly = AdaptiveStreamAssembly(context, store, id, target, outputFormat, hls = false)
        try {
            val fetcher = AdaptiveStreamFetcher(assembly, url, requestHeaders, cookieProvider, browserProfileBound,
                allowMediaHttpDowngrade = true, // DASH media segments: same owner decision as HLS; no sensitive resource here
                useOkHttp = DownloadAdvancedPreferences(context).enabled(AdvancedDownloadFlag.OKHTTP),
                pacer = pacer, transferProxy = transferProxy)
            val body = ByteArrayOutputStream()
            val effectiveUrl = fetcher.read(url, body, 2L * 1024 * 1024,
                resourceLabel = "o manifest DASH")
            // Some CDNs gzip the manifest despite identity encoding being
            // requested; decode by magic bytes under the same size ceiling.
            val bytes = DownloadHls.decodePlaylistText(body.toByteArray())
                .toByteArray(Charsets.UTF_8)
            validateClearDashXml(bytes)
            val parsingContext = currentCoroutineContext()
            val manifest = BoundedDashManifestParser(checkActive = { parsingContext.ensureActive() })
                .parse(Uri.parse(effectiveUrl), bytes.inputStream())
            val durationUs = if (manifest.periodCount == 1) manifest.getPeriodDurationUs(0) else C.TIME_UNSET
            if (manifest.dynamic || durationUs <= 0 || manifest.getPeriod(0).startMs != 0L)
                throw Unsupported("Somente DASH sob demanda com um período contínuo é suportado.")
            val sets = manifest.getPeriod(0).adaptationSets
            val video = sets.filter { it.type == C.TRACK_TYPE_VIDEO }.flatMap { it.representations }
                .maxByOrNull { it.format.bitrate } ?: throw Unsupported("DASH sem faixa de vídeo identificável.")
            val tracks = listOf(StreamTrackType.VIDEO to video) + sets.mapNotNull { set ->
                val type = when (set.type) {
                    C.TRACK_TYPE_AUDIO -> StreamTrackType.AUDIO
                    C.TRACK_TYPE_TEXT -> StreamTrackType.SUBTITLE
                    C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_METADATA -> return@mapNotNull null
                    else -> throw Unsupported("DASH com grupo de mídia não reconhecido.")
                }
                val representation = set.representations.maxByOrNull { it.format.bitrate }
                    ?: throw Unsupported("DASH com grupo sem faixa disponível.")
                type to representation
            }
            if (tracks.size > 17) throw Unsupported("Quantidade de faixas DASH acima do limite de montagem.")
            tracks.forEach { (_, representation) ->
                if (representation.format.drmInitData != null || representation.presentationTimeOffsetUs != 0L)
                    throw Unsupported("Faixa DASH protegida ou com deslocamento de tempo não suportado.")
                val index = representation.index
                    ?: throw Unsupported("DASH com índice externo não suportado nesta montagem.")
                if (index.getSegmentCount(durationUs) !in 1L..MAX_DASH_SEGMENTS.toLong())
                    throw Unsupported("DASH com índice aberto ou número de segmentos acima do limite.")
            }
            val size = mobileGuard?.let { knownAdaptivePayloadBytes(sequence {
                tracks.forEach { (_, track) ->
                    val index = checkNotNull(track.index)
                    val first = index.firstSegmentNum
                    track.initializationUri?.let { yield(it.length.takeIf { n -> n > 0 }) }
                    for (offset in 0 until index.getSegmentCount(durationUs)) {
                        parsingContext.ensureActive()
                        yield(index.getSegmentUrl(Math.addExact(first, offset)).length.takeIf { n -> n > 0 })
                    }
                }
            }) }
            mobileGuard?.check(size, immediately = true)
            if (mobileGuard != null) fetcher.beforeMediaBody = { immediate -> mobileGuard.check(size, immediate) }
            // The MPD and its effective URL are hashed, never stored as plaintext.
            // Any changed manifest, signed base URL or representation resets staged parts.
            val fingerprint = DownloadStore.digest(effectiveUrl.toByteArray(Charsets.UTF_8) + bytes)
            val partCounts = tracks.map { (_, representation) ->
                val index = checkNotNull(representation.index)
                (index.getSegmentCount(durationUs) + if (representation.initializationUri != null) 1L else 0L).toInt()
            }
            assembly.assemble(durationUs / 1_000_000.0, fingerprint, partCounts) { _, checkpoint ->
                tracks.mapIndexed { number, (type, representation) ->
                    val base = representation.baseUrls.firstOrNull()?.url
                        ?: throw Unsupported("DASH sem endereço da faixa.")
                    val index = checkNotNull(representation.index)
                    val count = index.getSegmentCount(durationUs)
                    val first = index.firstSegmentNum
                    val initialization = representation.initializationUri
                    if (type == StreamTrackType.SUBTITLE && initialization == null && count != 1L)
                        throw Unsupported("As legendas DASH segmentadas sem inicialização não podem ser sincronizadas.")
                    val initParts = if (initialization == null) 0 else 1
                    val file = checkpoint.stageTrack(number, count.toInt() + initParts) { partIndex, output ->
                        if (initParts == 1 && partIndex == 0) {
                            val init = requireNotNull(initialization)
                            fetcher.read(init.resolveUriString(base), output, 16L * 1024 * 1024, dashSpan(init),
                                manifestUrl = effectiveUrl, resourceLabel = "a inicialização DASH")
                        } else {
                            val offset = partIndex - initParts
                            val part = index.getSegmentUrl(Math.addExact(first, offset.toLong()))
                            val limit = if (type == StreamTrackType.SUBTITLE) 2L * 1024 * 1024 else 1024L * 1024 * 1024
                            fetcher.read(part.resolveUriString(base), output, limit, dashSpan(part),
                                manifestUrl = effectiveUrl, resourceLabel = "um segmento DASH")
                        }
                    }
                    val demuxer = file.inputStream().use { localStreamDemuxer(it.readNBytesCompat(4096), type) }
                    if (demuxer != LocalStreamDemuxer.MP4 &&
                        !(type == StreamTrackType.SUBTITLE && demuxer == LocalStreamDemuxer.WEBVTT))
                        throw Unsupported("A montagem DASH aceita faixas MP4 e legendas WebVTT completas.")
                    if (demuxer == LocalStreamDemuxer.WEBVTT && file.readText().contains("X-TIMESTAMP-MAP", true))
                        throw Unsupported("O deslocamento da legenda DASH não pode ser preservado.")
                    StreamMuxInput(file.absolutePath, demuxer, type, representation.format.language,
                        representation.format.label)
                }
            }
        } catch (_: AdaptiveTransferPaused) {
            false
        }
    }
}

@UnstableApi
private fun dashSpan(part: RangedUri): DownloadHls.ByteSpan? = when {
    part.length > 0 -> DownloadHls.ByteSpan(part.start, part.length)
    part.length == C.LENGTH_UNSET.toLong() && part.start == 0L -> null
    else -> throw DownloadAdaptiveTransfer.Unsupported("Faixa DASH sem limite verificável.")
}

internal fun validateClearDashXml(bytes: ByteArray) {
    if (bytes.any { it == 0.toByte() })
        throw DownloadAdaptiveTransfer.Unsupported("A montagem DASH aceita apenas manifestos UTF-8.")
    val text = String(bytes, Charsets.UTF_8)
    if (Regex("""<\s*!\s*(?:DOCTYPE|ENTITY)\b""", RegexOption.IGNORE_CASE).containsMatchIn(text))
        throw DownloadAdaptiveTransfer.Unsupported("A declaração do manifesto DASH não é suportada.")
    if (Regex("""<\s*(?:[\w.-]+:)?ContentProtection\b""", RegexOption.IGNORE_CASE).containsMatchIn(text))
        throw DownloadAdaptiveTransfer.Unsupported("Vídeo com proteção DRM não é suportado.")
}


/** Media3 materializes repeats during parsing, before a representation index exists. */
@UnstableApi
internal class BoundedDashManifestParser(
    private val maxPerTimeline: Int = MAX_DASH_SEGMENTS,
    private val maxAcrossTimelines: Int = 100_000,
    private val checkActive: () -> Unit = {},
) : DashManifestParser() {
    private var inTimeline = 0
    private var total = 0

    override fun parseSegmentTimeline(
        xpp: XmlPullParser, timescale: Long, periodDurationMs: Long,
    ): List<SegmentTimelineElement> {
        inTimeline = 0
        checkActive()
        return super.parseSegmentTimeline(xpp, timescale, periodDurationMs)
    }

    override fun buildSegmentTimelineElement(startTime: Long, duration: Long): SegmentTimelineElement {
        checkActive()
        if (inTimeline >= maxPerTimeline || total >= maxAcrossTimelines) {
            throw DownloadAdaptiveTransfer.Unsupported("A linha do tempo DASH excede o limite de montagem.")
        }
        inTimeline++
        total++
        return super.buildSegmentTimelineElement(startTime, duration)
    }
}
