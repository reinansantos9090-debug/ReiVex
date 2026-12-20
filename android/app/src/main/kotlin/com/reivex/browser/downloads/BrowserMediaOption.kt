package com.reivex.browser.downloads

import org.json.JSONObject
import java.net.URI

/**
 * A media URL exposed by the visible player DOM or an HLS master playlist
 * already available to the browser. This is a candidate, not proof that the
 * server grants download access; the real transfer still verifies HTTP/format.
 */
internal data class BrowserMediaOption(
    val url: String,
    val page: String,
    val frame: String,
    val quality: String,
    val format: String,
    val origin: String,
    val mimeHint: String = "",
    val separateAudio: Boolean = false,
    val masterUrl: String = "",
    val estimatedBytes: Long? = null,
    val receivedAt: Long = System.nanoTime() / 1_000_000,
    val disposition: String = "",
    val reportedMime: String? = null,
    val captureEvidence: BrowserCaptureSourceEvidence? = null,
    // Shelf hint merges are useful for discovery, but package labels must come from one observation.
    val packageNameObservation: PackageNameObservation? = null,
    // Native parser evidence only. Never populate from a WebMessage or a quality label.
    val hlsPeakBandwidth: BrowserHlsPeakBandwidth? = null,
    val hlsVariantMetadata: BrowserHlsVariantMetadata? = null,
) {
    data class PackageNameObservation(val disposition: String, val mimeHint: String)

    fun unmergedPackageNameObservation(): PackageNameObservation =
        packageNameObservation ?: PackageNameObservation(disposition, mimeHint)

    fun presentationEvidence(): BrowserCaptureSourceEvidence =
        captureEvidence ?: BrowserCaptureSourceEvidence.fromCapture(origin, receivedAt)

    val fromObservedResponse: Boolean
        get() = origin == "attachment" || origin == "response-media" || origin == "response-file" || origin == "range-media"

    companion object {
        fun parse(obj: JSONObject): BrowserMediaOption? = runCatching {
            BrowserMediaOption(
                url = obj.getString("url"),
                page = obj.getString("page"),
                frame = obj.getString("frame"),
                quality = obj.optString("quality").trim().take(48),
                format = obj.optString("format").lowercase(),
                origin = obj.optString("origin").lowercase(),
                mimeHint = obj.optString("mimeHint").lowercase().take(80),
                separateAudio = obj.optBoolean("separateAudio"),
                masterUrl = obj.optString("masterUrl"),
                disposition = obj.optString("disposition").take(512).filterNot { it.isISOControl() },
                estimatedBytes = obj.optLong("estimatedBytes").takeIf { it in 1..(2L*1024*1024*1024*1024) },
                reportedMime = obj.optString("reportedMime").trim().lowercase(java.util.Locale.ROOT)
                    .takeIf { it.length <= 80 && reportedMimePattern.matches(it) },
            ).takeIf(::eligible)?.let { option ->
                if (option.fromObservedResponse) option else option.copy(reportedMime = null)
            }
        }.getOrNull()

        private val reportedMimePattern = Regex("[a-z0-9][a-z0-9!_.+-]{0,38}/[a-z0-9][a-z0-9!_.+-]{0,38}")

        fun eligible(value: BrowserMediaOption): Boolean = runCatching {
            DownloadHttp.validateUrl(value.url)
            DownloadHttp.validateUrl(value.page)
            if(value.masterUrl.isNotBlank())DownloadHttp.validateUrl(value.masterUrl)
            val media = URI(value.url)
            val path = media.path.orEmpty().lowercase()
            val knownMedia = listOf(
                ".m3u8", ".mpd", ".mp4", ".mkv", ".webm", ".m4v", ".mov", ".ts", ".m2ts",
            ).any { path.endsWith(it) }
            value.url.length in 8..16384 && value.page.length in 8..16384 &&
                value.masterUrl.length<=16384 &&
                value.frame.length in 1..100 &&
                media.rawUserInfo == null &&
                value.format in setOf("hls", "video", "dash", "audio", "file", "subtitle") &&
                value.origin in setOf("visible-video", "source", "quality-link", "master", "attachment", "response-media", "response-file", "range-media", "download-link", "source-audio", "subtitle-track") &&
                (value.format != "file" || value.origin in setOf("attachment", "download-link", "response-file")) &&
                (value.origin != "source-audio" || value.format == "audio") &&
                ((value.origin == "subtitle-track") == (value.format == "subtitle")) &&
                (value.format != "subtitle" || isDownloadSubtitle(path)) &&
                (value.format != "audio" || value.mimeHint.startsWith("audio/")) &&
                (value.origin != "attachment" || value.disposition.substringBefore(';').trim().equals("attachment", true)) &&
                (value.origin !in setOf("response-media", "range-media") || value.mimeHint.startsWith("audio/") || value.mimeHint.startsWith("video/")) &&
                (value.origin != "response-file" || (value.format == "file" &&
                    value.mimeHint in setOf("application/pdf", "application/epub+zip", "application/zip"))) &&
                (knownMedia || value.origin in setOf("visible-video", "attachment", "response-media", "response-file", "range-media", "download-link", "source-audio", "subtitle-track") ||
                    value.origin == "master" ||
                    (value.origin == "source" &&
                        (value.mimeHint.startsWith("video/") ||
                            value.mimeHint.contains("mpegurl") ||
                            value.mimeHint.contains("dash+xml")))) &&
                value.quality.none { it == '\r' || it == '\n' || it.isISOControl() } &&
                BrowserDownloadTargetPolicy.allows(value.url, value.mimeHint, value.disposition,
                    responseObserved = value.fromObservedResponse,
                    declaredAudio = value.origin == "source-audio")
        }.getOrDefault(false)
    }
}

/** Deduplicate the selected player rendition and independent page/manifest options. */
internal data class BrowserDownloadChoice(
    val url: String,
    val page: String,
    val quality: String,
    val format: String,
    val separateAudio: Boolean,
    val capture: PlayerMediaCandidate?,
    val estimatedBytes: Long? = null,
    val mimeHint: String = "",
    val disposition: String = "",
    val confirmedResponse: Boolean = false,
    val declaredAudio: Boolean = false,
    val origin: String = "",
    val reportedMime: String? = null,
    val captureEvidence: BrowserCaptureSourceEvidence? = null,
    // Master playlist this variant came from, when known. Kept so package
    // grouping can tell renditions of one video from independent files and
    // so a separate-audio variant is never treated as a standalone file.
    val masterUrl: String = "",
    // Native receipt time of the newest observation merged into this choice.
    // Only a tie-breaker between duplicate sources; never shown to the user.
    val receivedAt: Long = 0L,
    // Other detected sources of this same rendition (same format, quality
    // and audio layout, different URL/host/token), best evidence first.
    // They stay selectable; grouping only removes the duplicate rows.
    val alternates: List<BrowserDownloadChoice> = emptyList(),
) {
    /** How many detected sources this row represents, itself included. */
    val sourceCount: Int get() = 1 + alternates.size

    /** URL to enqueue. With separate audio the master is the only URL
     * that carries every rendition; the engine muxes video+audio from
     * it. Trade-off: the engine picks the highest-bandwidth variant of
     * the master, which may be above the quality row the user tapped. */
    val downloadUrl: String
        get() = if (separateAudio && masterUrl.isNotBlank() && masterUrl != url) masterUrl else url
}

/**
 * Rendition identity shared by the detected-media list and the package.
 *
 * Two URLs are the same rendition when format, quality height, audio layout
 * and container agree. Direct video files additionally need the same file
 * stem, so distinct episodes that merely share a quality never collapse.
 * Unknown quality is never grouped: it may be any content.
 */
internal object BrowserMediaRendition {
    private val heightPattern = Regex("""(?i)(?:^|[^0-9])(\d{2,4})\s*p(?:\d{2,3}(?:fps)?)?(?:[^a-z0-9]|$)""")
    private val dimensionsPattern = Regex("""(?i)(?:^|[^0-9])(\d{2,4})\s*[x×]\s*(\d{2,4})(?:[^0-9]|$)""")
    private val containers = setOf(
        "m3u8", "mpd", "mp4", "mkv", "webm", "m4v", "mov", "ts", "m2ts",
        "avi", "flv", "wmv", "3gp", "mpg", "mpeg",
    )
    private val genericStems = setOf(
        "index", "master", "playlist", "manifest", "stream", "video", "media",
        "file", "download", "output", "chunk", "segment", "variant", "rendition",
        "hls", "dash", "source", "player", "watch", "embed", "default", "main",
    )

    /** Quality height in pixels, or null when the label carries none. */
    fun height(quality: String): Int? {
        heightPattern.find(quality)?.groupValues?.get(1)?.toIntOrNull()
            ?.takeIf { it in 90..4320 }?.let { return it }
        val dimensions = dimensionsPattern.find(quality) ?: return null
        val width = dimensions.groupValues[1].toIntOrNull() ?: return null
        val height = dimensions.groupValues[2].toIntOrNull() ?: return null
        // Vertical video reports 1080x1920; the smaller side is the quality.
        return minOf(width, height).takeIf { it in 90..4320 }
    }

    fun isRendition(format: String, quality: String): Boolean =
        format in setOf("hls", "dash", "video") && height(quality) != null

    private fun container(url: String, format: String, mimeHint: String): String {
        val extension = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
            .substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        if (extension in containers) return extension
        return when (format) {
            "hls" -> "m3u8"
            "dash" -> "mpd"
            else -> mimeHint.substringBefore(';').substringAfter('/', "")
                .takeIf { it.isNotBlank() && it.length <= 16 } ?: "sem-container"
        }
    }

    /**
     * File stem without extension, quality tokens or separators, or null
     * when the name is generic/technical and cannot identify the content.
     */
    fun stem(url: String): String? {
        val name = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
            .substringAfterLast('/').lowercase(java.util.Locale.ROOT)
        val stem = name.substringBeforeLast('.', name)
            .replace(Regex("""(?i)(?:^|[^a-z0-9])(?:\d{2,4}p|2160|1440|1080|720|480|360|240)(?=[^a-z0-9]|$)"""), " ")
            .filter { it.isLetterOrDigit() }
        return stem.takeIf { it.length >= 3 && it !in genericStems && !it.all(Char::isDigit) }
    }

    /** Key shared by duplicate sources of one rendition, or null to keep apart. */
    fun duplicateKey(
        format: String, quality: String, separateAudio: Boolean, url: String, mimeHint: String = "",
    ): String? {
        val height = height(quality) ?: return null
        if (format !in setOf("hls", "dash", "video")) return null
        val base = "$format|$height|$separateAudio|${container(url, format, mimeHint)}"
        if (format != "video") return base
        // A direct file needs content identity too: episode-720p.mp4 from
        // two CDNs is one rendition, ep01-720p and ep02-720p are not.
        return stem(url)?.let { "$base|$it" }
    }

    /**
     * Keys that tie renditions of the same content together across
     * qualities: the master they were expanded from, the duplicate-source
     * key, and a meaningful file stem. Used only to preselect one quality
     * per video in the package; every candidate stays listed.
     */
    fun contentKeys(
        format: String, quality: String, separateAudio: Boolean,
        url: String, masterUrl: String, mimeHint: String = "",
    ): List<String> {
        if (!isRendition(format, quality)) return emptyList()
        return listOfNotNull(
            masterUrl.takeIf { it.isNotBlank() }?.let { "master|$it" },
            duplicateKey(format, quality, separateAudio, url, mimeHint)?.let { "dup|$it" },
            stem(url)?.let { "$format-stem|$it" },
        )
    }

    /** Stronger evidence that this source is the real, playable rendition. */
    fun evidenceRank(
        playerConfirmed: Boolean, confirmedResponse: Boolean, origin: String,
        captureSource: BrowserCaptureSourceEvidence.Source?,
    ): Int = when {
        playerConfirmed -> 4
        confirmedResponse ||
            captureSource == BrowserCaptureSourceEvidence.Source.PAGE_REPORTED_RESPONSE -> 3
        origin == "master" ||
            captureSource == BrowserCaptureSourceEvidence.Source.PLAYLIST_VARIANT -> 2
        origin in setOf("visible-video", "source", "quality-link", "download-link") ||
            captureSource == BrowserCaptureSourceEvidence.Source.PAGE_LINK ||
            captureSource == BrowserCaptureSourceEvidence.Source.PAGE_OR_PLAYER_HINT -> 1
        else -> 0
    }
}

internal object BrowserMediaResults {
    fun combine(
        confirmed: List<PlayerMediaCandidate>,
        discovered: List<BrowserMediaOption>,
    ): List<BrowserDownloadChoice> {
        val byUrl = LinkedHashMap<String, BrowserDownloadChoice>()
        discovered.filter(BrowserMediaOption::eligible).forEach { option ->
            val previous=byUrl[option.url]
            val quality=option.quality.takeUnless { it.isBlank() || it=="Qualidade não informada" }
                ?: previous?.quality ?: option.quality
            byUrl[option.url]=BrowserDownloadChoice(option.url,option.page,quality.ifBlank {"Qualidade não informada"},
                option.format,option.separateAudio || previous?.separateAudio == true,null,
                option.estimatedBytes ?: previous?.estimatedBytes,
                option.mimeHint.ifBlank { previous?.mimeHint.orEmpty() },
                option.disposition.ifBlank { previous?.disposition.orEmpty() },
                option.fromObservedResponse || previous?.confirmedResponse == true,
                option.origin == "source-audio" || previous?.declaredAudio == true,
                option.origin.ifBlank { previous?.origin.orEmpty() },
                option.reportedMime ?: previous?.reportedMime,
                BrowserCaptureSourceEvidence.mostRecent(listOf(
                    option.presentationEvidence(),
                    previous?.takeIf { it.page == option.page }?.captureEvidence,
                )),
                option.masterUrl.ifBlank { previous?.masterUrl.orEmpty() },
                maxOf(option.receivedAt, previous?.receivedAt ?: 0L),
            )
        }
        confirmed.filter(PlayerMediaCandidate::eligible).forEach { item ->
            val previous = byUrl[item.url]
            byUrl[item.url] = BrowserDownloadChoice(
                url = item.url,
                page = item.page,
                quality = previous?.quality?.takeIf { it != "Qualidade não informada" } ?: "${item.height}p",
                format = previous?.format ?: if (item.source == "hls") "hls" else "video",
                separateAudio = previous?.separateAudio == true,
                capture = item,
                estimatedBytes = previous?.estimatedBytes,
                mimeHint = previous?.mimeHint.orEmpty(),
                disposition = previous?.disposition.orEmpty(),
                confirmedResponse = previous?.confirmedResponse == true,
                declaredAudio = previous?.declaredAudio == true,
                origin = previous?.origin.orEmpty(),
                reportedMime = previous?.reportedMime,
                captureEvidence = previous?.takeIf { it.page == item.page }?.captureEvidence
                    ?: BrowserCaptureSourceEvidence.fromCapture(null, null, playerOnly = true),
                masterUrl = previous?.masterUrl.orEmpty(),
                receivedAt = maxOf(item.receivedAt, previous?.receivedAt ?: 0L),
            )
        }
        // A master selects among these variants; it is not another resolution.
        val expandedMasters=discovered.filter { BrowserMediaOption.eligible(it) &&
            it.masterUrl.isNotBlank() && it.url!=it.masterUrl && byUrl.containsKey(it.url) }
            .map { it.masterUrl }.toSet()
        // The same rendition often arrives from two masters/CDNs or with a
        // rotated token, which exact-URL dedup cannot collapse (the list
        // showed 1080p HLS twice, 720p HLS twice...). Group those sources
        // into one row: the best-evidenced source is the representative and
        // the rest stay reachable as alternates, never silently dropped.
        val grouped = byUrl.values.filter { it.url !in expandedMasters }
            .groupBy { choice ->
                BrowserMediaRendition.duplicateKey(
                    choice.format, choice.quality, choice.separateAudio, choice.url, choice.mimeHint,
                ) ?: "url|${choice.url}"
            }
            .values.map { sources ->
                if (sources.size == 1) sources.single() else {
                    val ranked = sources.sortedWith(
                        compareByDescending<BrowserDownloadChoice> {
                            BrowserMediaRendition.evidenceRank(
                                it.capture != null, it.confirmedResponse, it.origin, it.captureEvidence?.source,
                            )
                        }.thenByDescending { it.estimatedBytes != null }
                            .thenByDescending { it.receivedAt }
                            .thenBy { it.url },
                    )
                    ranked.first().copy(alternates = ranked.drop(1))
                }
            }
        return grouped.sortedWith(
            compareBy<BrowserDownloadChoice> {
                // Prioritize the original, playable media resource over a
                // gateway/player page. Keep all qualities selectable.
                val kind=DownloadSourceSelection.kind(it.url)
                when(kind) {
                    DownloadSourceSelection.Kind.DIRECT_FILE, DownloadSourceSelection.Kind.ORDINARY_FILE -> 0
                    DownloadSourceSelection.Kind.STREAM_MANIFEST -> 1
                    DownloadSourceSelection.Kind.POSSIBLE_MEDIA -> 2
                    DownloadSourceSelection.Kind.PAGE_OR_GATEWAY -> 3
                }
            }.thenByDescending {
                BrowserMediaRendition.height(it.quality) ?: 0
            }.thenBy {
                if(it.url.substringBefore('?').endsWith(".mp4",true))0 else 1
            }.thenByDescending {it.capture!=null}
                .thenBy {it.url},
        )
    }
}


/** Bounded in-memory candidates for a WebView. Clear on top-level navigation. */
internal class BrowserMediaShelf(private val capacity: Int = 96) {
    private val entries = LinkedHashMap<Pair<String, String>, BrowserMediaOption>()

    private fun BrowserMediaOption.fromResponse() = fromObservedResponse
    private fun BrowserMediaOption.fresh(now: Long) =
        now - receivedAt in 0L..(if (fromResponse()) 600_000L else 60_000L)

    fun record(item: BrowserMediaOption) {
        val key = item.frame to item.url
        val previous = entries[key]?.takeIf { it.fresh(item.receivedAt) }
        if (previous == null && key !in entries && entries.size >= capacity) {
            val evict = entries.entries.firstOrNull { !it.value.fresh(item.receivedAt) }
                ?: entries.entries.firstOrNull { !it.value.fromResponse() }
                ?: entries.entries.firstOrNull().takeIf { item.fromResponse() }
                ?: return
            entries.remove(evict.key)
        }
        // A DOM hint may complement but must not recast a real audio response
        // as a generic file or extend the original response's lifetime.
        val preferred = previous?.takeIf { it.fromResponse() && !item.fromResponse() } ?: item
        val fallback = if (preferred === item) previous else item
        val masterUrl = preferred.masterUrl.ifBlank { fallback?.masterUrl.orEmpty() }
        val merged = preferred.copy(
            quality = preferred.quality.takeUnless { it.isBlank() || it == "Qualidade não informada" }
                ?: fallback?.quality ?: preferred.quality,
            masterUrl = masterUrl,
            estimatedBytes = preferred.estimatedBytes ?: fallback?.estimatedBytes,
            disposition = preferred.disposition.ifBlank { fallback?.disposition.orEmpty() },
            mimeHint = preferred.mimeHint.ifBlank { fallback?.mimeHint.orEmpty() },
            reportedMime = preferred.reportedMime ?: fallback?.reportedMime,
            separateAudio = preferred.separateAudio || fallback?.separateAudio == true,
            packageNameObservation = preferred.unmergedPackageNameObservation(),
            hlsPeakBandwidth = (preferred.hlsPeakBandwidth ?: fallback?.hlsPeakBandwidth)?.takeIf {
                preferred.format == "hls" && it.belongsTo(preferred.page, preferred.url, masterUrl)
            },
            hlsVariantMetadata = if (preferred.format == "hls") BrowserHlsVariantMetadata.freshestQualified(
                preferred.page, preferred.frame, preferred.url, masterUrl, item.receivedAt,
                preferred.hlsVariantMetadata, fallback?.hlsVariantMetadata,
            ) else null,
            captureEvidence = BrowserCaptureSourceEvidence.mostRecent(listOf(
                preferred.presentationEvidence(),
                fallback?.takeIf { it.page == preferred.page }?.presentationEvidence(),
            )),
        )
        // Keep insertion order by observation time for predictable evictions.
        if (preferred === item) entries.remove(key)
        entries[key] = merged
    }

    fun contains(item: BrowserMediaOption, now: Long = System.nanoTime() / 1_000_000): Boolean =
        entries[item.frame to item.url]?.fresh(now) == true

    fun available(now: Long = System.nanoTime() / 1_000_000): List<BrowserMediaOption> =
        entries.values.filter { it.fresh(now) }

    fun clear() = entries.clear()
}
