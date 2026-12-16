package com.reivex.browser.downloads

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URL

/** Expand a playlist already declared by the visible player, without playing media. */
internal object BrowserHlsDiscovery {
    private const val MAX_BYTES=1024*1024

    fun variants(text:String,baseUrl:String,source:BrowserMediaOption):List<BrowserMediaOption> {
        if(!text.trimStart().startsWith("#EXTM3U") || text.length>MAX_BYTES)return emptyList()
        val lines=text.lineSequence().map(String::trim).toList()
        return lines.indices.asSequence().filter {lines[it].startsWith("#EXT-X-STREAM-INF:")}
            .take(32).mapNotNull { index ->
                val attrs=DownloadHls.attributes(lines[index])
                val next=lines.drop(index+1).asSequence()
                    .takeWhile {!it.startsWith("#EXT-X-STREAM-INF:")}
                    .firstOrNull {it.isNotBlank() && !it.startsWith('#')} ?: return@mapNotNull null
                val link=runCatching {URL(URL(baseUrl),next).toString()}.getOrNull()
                    ?: return@mapNotNull null
                val height=attrs["RESOLUTION"]?.substringAfter('x',"")?.toIntOrNull()
                    ?: qualityNumber(attrs["NAME"])
                    ?: qualityNumber(link)
                    ?: return@mapNotNull null
                if(height !in 90..4320)return@mapNotNull null
                val receivedAt = System.nanoTime()/1_000_000
                val presentationAttributes = BrowserHlsPresentationAttributes.parseVariantLine(lines[index])
                source.copy(url=link,quality="${height}p",format="hls",origin="master",
                    mimeHint="application/vnd.apple.mpegurl",masterUrl=source.url,
                    separateAudio=attrs.containsKey("AUDIO"),estimatedBytes=null,
                    receivedAt=receivedAt, reportedMime=null, packageNameObservation=null,
                    hlsPeakBandwidth=BrowserHlsPeakBandwidth.fromNativeMaster(
                        presentationAttributes, source.page, link, source.url, receivedAt,
                    ),
                    hlsVariantMetadata=BrowserHlsVariantMetadata.fromNativeMaster(
                        presentationAttributes, source.page, source.frame, link, source.url, receivedAt,
                    ),
                    captureEvidence=BrowserCaptureSourceEvidence.fromCapture(null, null, derivedVariant = true))
                    .takeIf(BrowserMediaOption::eligible)
            }.groupBy { it.url }.values.map { sameUrl ->
                val first = sameUrl.first()
                val peak = first.hlsPeakBandwidth
                // The picker keeps one row. Contradictory declarations for its exact URL are unknown.
                val peakConflict = sameUrl.any { it.hlsPeakBandwidth?.bitsPerSecond != peak?.bitsPerSecond }
                if (sameUrl.size == 1) first else first.copy(
                    hlsPeakBandwidth = if (peakConflict) peak?.withoutDeclaration() else peak,
                    hlsVariantMetadata = first.hlsVariantMetadata?.withConsistentDeclarations(
                        sameUrl.drop(1).mapNotNull { it.hlsVariantMetadata },
                    ),
                )
            }
    }

    suspend fun inspect(source:BrowserMediaOption,headers:Map<String,String>,
        cookieProvider:DownloadCookieProvider?=null,browserProfileBound:Boolean=false):List<BrowserMediaOption> =
        withContext(Dispatchers.IO) {
            if(!isProbeCandidate(source) || !BrowserMediaOption.eligible(source))return@withContext emptyList()
            val prefixProbe = source.format != "hls" && !source.mimeHint.contains("mpegurl", true)
            // An extensionless source can still be a playlist. Probe its
            // prefix, and do not read a file body unless it actually starts
            // with the playlist signature. Both modes cancel on navigation.
            val playlist = BrowserHlsSize.fetchPlaylist(source.url, headers, prefixProbe,
                cookieProvider,browserProfileBound)
                ?: return@withContext emptyList()
            variants(playlist.text.orEmpty(), playlist.url, source)
        }

    fun isProbeCandidate(source:BrowserMediaOption):Boolean {
        if(!BrowserMediaOption.eligible(source) || source.masterUrl.isNotBlank())return false
        if(source.format=="hls" || source.mimeHint.contains("mpegurl",true))return true
        if(source.format!="video")return false
        val path=runCatching {URL(source.url).path.lowercase()}.getOrDefault("")
        return listOf(".mp4",".mkv",".webm",".mov",".m4v",".ts",".m2ts",".mpd")
            .none(path::endsWith)
    }

    private fun validHeight(value: String?): Int? =
        value?.toIntOrNull()?.takeIf { it in 90..4320 }

    private fun qualityNumber(value:String?):Int? {
        if(value.isNullOrBlank())return null
        // Prefer explicit pixel dimensions or a p-suffixed height. Never
        // interpret a date, ID, or arbitrary number in a directory as quality.
        val dimensions=Regex("""(?:^|[^0-9])\\d{2,4}\\s*[x×]\\s*(\\d{2,4})(?:[^0-9]|${'$'})""",RegexOption.IGNORE_CASE)
        dimensions.find(value)?.groupValues?.get(1)?.let(::validHeight)?.let{return it}
        val explicitHeight=Regex("""(?:^|[^0-9])(\\d{2,4})\\s*p(?:[^a-z]|${'$'})""",RegexOption.IGNORE_CASE)
        explicitHeight.find(value)?.groupValues?.get(1)?.let(::validHeight)?.let{return it}

        val url=runCatching {URL(value)}.getOrNull() ?:
            return value.trim().toIntOrNull()?.let { validHeight(it.toString()) }
        val leaf=url.path.substringAfterLast('/')
        val stem=leaf.substringBeforeLast('.',leaf)
        val pathPattern=Regex("""(?:^|[-_.])(\\d{2,4})p${'$'}""",RegexOption.IGNORE_CASE)
        pathPattern.find(stem)?.groupValues?.get(1)?.let(::validHeight)?.let{return it}
        return url.query.orEmpty().split('&').asSequence().mapNotNull { parameter ->
            val parts=parameter.split('=',limit=2)
            if(parts.size!=2 || parts[0].lowercase() !in setOf("quality","resolution","res","height","q","label"))null
            else parts[1].trim().toIntOrNull()?.let { validHeight(it.toString()) }
                ?: explicitHeight.find(parts[1])?.groupValues?.get(1)?.let(::validHeight)
                ?: dimensions.find(parts[1])?.groupValues?.get(1)?.let(::validHeight)
        }.firstOrNull()
    }
}
