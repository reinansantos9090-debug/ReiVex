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
                ".avi", ".wmv", ".flv", ".3gp", ".mpeg", ".mpg",
                ".png", ".jpg", ".jpeg", ".webp", ".gif", ".avif", ".heic", ".heif", ".bmp", ".svg", ".tif", ".tiff", ".ico",
                ".apk", ".apks", ".apkm", ".xapk", ".aab", ".exe", ".msi", ".dmg", ".deb", ".rpm", ".jar",
                ".pdf", ".epub", ".txt", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".odt", ".ods", ".odp",
                ".rtf", ".csv", ".md", ".srt", ".vtt", ".ass", ".ssa", ".ttml",
                ".zip", ".rar", ".7z", ".tar", ".gz", ".bz2", ".xz", ".zst", ".tgz", ".iso",
                ".mp3", ".m4a", ".aac", ".ogg", ".oga", ".opus", ".wav", ".flac", ".aiff", ".aif", ".wma",
            ).any { path.endsWith(it) }
            val imageExtensions = setOf("png","jpg","jpeg","webp","gif","avif","heic","heif","bmp","svg","tif","tiff","ico")
            val appExtensions = setOf("apk","apks","apkm","xapk","aab","exe","msi","dmg","deb","rpm","jar")
            val documentExtensions = setOf("pdf","epub","txt","doc","docx","xls","xlsx","ppt","pptx","odt","ods",
                "odp","rtf","csv","md","srt","vtt","ass","ssa","ttml")
            val archiveExtensions = setOf("zip","rar","7z","tar","gz","bz2","xz","zst","tgz","iso")
            val audioExtensions = setOf("mp3","m4a","aac","ogg","oga","opus","wav","flac","aiff","aif","wma")
            val videoExtensions = setOf("mp4","mkv","webm","m4v","mov","ts","m2ts","avi","wmv","flv","3gp","mpeg","mpg")
            val extension = path.substringAfterLast('.', "").lowercase()
            val type = value.mimeHint.substringBefore(';').trim()
            val transportSegmentMime = type in setOf("video/iso.segment", "video/mp2t")
            val notImage = appExtensions + documentExtensions + archiveExtensions + audioExtensions + videoExtensions
            val notApp = imageExtensions + documentExtensions + archiveExtensions + audioExtensions + videoExtensions
            val notDocument = imageExtensions + appExtensions + archiveExtensions + audioExtensions + videoExtensions
            val notArchive = imageExtensions + appExtensions + documentExtensions + audioExtensions + videoExtensions
            val notAudio = imageExtensions + appExtensions + documentExtensions + archiveExtensions
            val notVideo = imageExtensions + appExtensions + documentExtensions + archiveExtensions + audioExtensions
            val documentMimes = setOf(
                "application/pdf","application/epub+zip","application/msword","application/vnd.ms-excel",
                "application/vnd.ms-powerpoint","application/rtf","text/plain","text/csv","text/markdown",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "application/vnd.oasis.opendocument.text","application/vnd.oasis.opendocument.spreadsheet",
                "application/vnd.oasis.opendocument.presentation",
            )
            val archiveMimes = setOf(
                "application/zip","application/gzip","application/x-gzip","application/x-7z-compressed",
                "application/vnd.rar","application/x-rar-compressed","application/x-tar","application/x-bzip2",
                "application/x-xz","application/zstd","application/x-iso9660-image",
            )
            val categoryMatchesResource = when (value.format) {
                "image" -> extension in imageExtensions || (extension !in notImage && type.startsWith("image/"))
                "app" -> extension in appExtensions ||
                    (extension !in notApp && type == "application/vnd.android.package-archive")
                "document" -> extension in documentExtensions || (extension !in notDocument && type in documentMimes)
                "archive" -> extension in archiveExtensions || (extension !in notArchive && type in archiveMimes)
                "video" -> !transportSegmentMime && !type.startsWith("audio/") &&
                    (extension in videoExtensions || (extension !in notVideo && type.startsWith("video/")))
                // Audio-only MP4 tracks are valid: an audio MIME may override a video container extension,
                // but it must not override an unambiguous image, app, document, or archive extension.
                "audio" -> extension in audioExtensions || (extension !in notAudio && type.startsWith("audio/"))
                "hls" -> extension == "m3u8" || type.contains("mpegurl") || value.origin == "master"
                "dash" -> extension == "mpd" || type.contains("dash+xml")
                else -> true
            }
            value.url.length in 8..16384 && value.page.length in 8..16384 &&
                value.masterUrl.length<=16384 &&
                value.frame.length in 1..100 &&
                media.rawUserInfo == null &&
                value.format in setOf("hls", "video", "dash", "audio", "image", "app", "document", "archive", "file", "subtitle") &&
                value.origin in setOf("visible-video", "source", "quality-link", "master", "attachment", "response-media", "response-file", "range-media", "download-link", "source-audio", "subtitle-track") &&
                (value.format != "file" || value.origin in setOf("attachment", "download-link", "response-file")) &&
                (value.origin != "source-audio" || value.format == "audio") &&
                ((value.origin == "subtitle-track") == (value.format == "subtitle")) &&
                (value.format != "subtitle" || isDownloadSubtitle(path)) &&
                (value.format != "audio" || value.mimeHint.startsWith("audio/")) &&
                (value.origin != "attachment" || value.disposition.substringBefore(';').trim().equals("attachment", true)) &&
                (value.origin !in setOf("response-media", "range-media") || value.mimeHint.startsWith("audio/") ||
                    value.mimeHint.startsWith("video/") || value.mimeHint.startsWith("image/")) &&
                (value.origin != "response-file" || (value.format in setOf("image", "app", "document", "archive", "file") &&
                    (categoryMatchesResource || value.format == "file"))) &&
                categoryMatchesResource &&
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
)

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
            )
        }
        // A master selects among these variants; it is not another resolution.
        val expandedMasters=discovered.filter { BrowserMediaOption.eligible(it) &&
            it.masterUrl.isNotBlank() && it.url!=it.masterUrl && byUrl.containsKey(it.url) }
            .map { it.masterUrl }.toSet()
        return byUrl.values.filter { it.url !in expandedMasters }.sortedWith(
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
                Regex("(2160|1440|1080|720|480|360|240)p").find(it.quality)
                    ?.groupValues?.get(1)?.toIntOrNull() ?: 0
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
