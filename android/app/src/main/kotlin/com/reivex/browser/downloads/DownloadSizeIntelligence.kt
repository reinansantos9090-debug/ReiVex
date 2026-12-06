package com.reivex.browser.downloads

import kotlin.math.roundToLong

/**
 * Display-only size intelligence. A source can disclose a useful approximate
 * value even when its CDN endpoint sends neither Content-Length nor a usable
 * Content-Range. Never use an estimate for HTTP Range, content verification,
 * file truncation, or deciding when a transfer is complete.
 *
 * Only explicitly tagged sizes from shared metadata are trusted as hints;
 * arbitrary "1080p / 720p / 141" text is not a byte count.
 */
internal object DownloadSizeIntelligence {
    data class Evidence(val bytes:Long,val exact:Boolean,val source:String)

    private val annotatedSize=Regex(
        """(?i)(?:^|[\s|;,(\[])(?:tamanho(?:\s+do\s+arquivo)?|file[\s_-]*size|content[\s_-]*size|size|tam\.?)\s*[:=–—-]?\s*(\d{1,8}(?:[.,]\d{1,2})?)\s*(TiB|GiB|MiB|KiB|TB|GB|MB|KB|B)\b"""
    )

    fun stripSizeAnnotations(value:String):String =
        annotatedSize.replace(value," ").replace(Regex("""\s+""")," ").trim()

    fun fromSharedMetadata(vararg texts:String):Evidence? {
        for(text in texts) {
            if(text.isBlank() || text.length>16_384)continue
            val match=annotatedSize.find(text) ?: continue
            val number=match.groupValues[1].replace(',','.').toDoubleOrNull()
                ?.takeIf {it.isFinite() && it>0.0} ?: continue
            val unit=match.groupValues[2].uppercase()
            val multiplier=when(unit) {
                "TIB" -> 1024.0*1024*1024*1024
                "GIB" -> 1024.0*1024*1024
                "MIB" -> 1024.0*1024
                "KIB" -> 1024.0
                "TB" -> 1_000_000_000_000.0
                "GB" -> 1_000_000_000.0
                "MB" -> 1_000_000.0
                "KB" -> 1_000.0
                else -> 1.0
            }
            val bytes=number*multiplier
            // Long.MAX_VALUE rounds up to 2^63 as a Double, so exclude that boundary.
            if(bytes >= 1024.0 && bytes < Long.MAX_VALUE.toDouble()) {
                return Evidence(bytes.roundToLong(),false,"shared-metadata")
            }
        }
        return null
    }

    /**
     * Opportunistic URI metadata is a hint, never a verified response size.
     * Restrict to explicit byte-count parameters and plausible video lengths.
     * Small "size=720" quality selectors must never become 720 bytes.
     */
    fun fromUrlMetadata(url:String):Evidence? {
        val uri=runCatching{java.net.URI(url)}.getOrNull() ?: return null
        if(uri.scheme?.lowercase() !in setOf("http","https"))return null
        // Hydrax's chunked MP4 router carries its total byte count in the
        // URL fragment: mp4/chunk/{mediaId}/{size}/{chunkSize}/{quality}/{codec}.
        // Some storage-backed Hydrax routes use the same fields under mp4/r2.
        // Fragments are not sent to the HTTP server, so only trust this shape
        // on its mediastorage endpoint and never interpret arbitrary numbers.
        if(uri.host.equals("storage.googleapis.com",true) &&
            uri.rawPath.orEmpty().startsWith("/mediastorage/")) {
            val route=Regex(
                """(?i)^mp4/(?:chunk|r2)/\d+/(\d+)/\d+/(?:2160|1440|1080|720|480|360|240)p/[^/?#]+(?:\?.*)?$"""
            ).matchEntire(uri.rawFragment.orEmpty())
            val bytes=route?.groupValues?.getOrNull(1)?.toLongOrNull()
            if(bytes!=null && bytes in 1_048_576L..(2L*1024*1024*1024*1024))
                return Evidence(bytes,true,"hydrax-route-size")
        }
        val query=uri.rawQuery?.takeIf{it.length<=16384} ?: return null
        val names=setOf("file_size","filesize","download_size","content_length",
            "content-length","contentlength","response-content-length",
            "clen","size")
        for(param in query.split('&').take(100)) {
            val rawKey=param.substringBefore('=')
            val rawValue=param.substringAfter('=',"")
            val key=runCatching {
                java.net.URLDecoder.decode(rawKey,"UTF-8").lowercase()
            }.getOrNull() ?: continue
            if(key !in names || rawValue.length>48)continue
            val value=runCatching{
                java.net.URLDecoder.decode(rawValue,"UTF-8")
            }.getOrNull() ?: continue
            val bytes=value.toLongOrNull()
                ?: fromSharedMetadata("size $value")?.bytes
            if(bytes!=null && bytes in 1_048_576L..(2L*1024*1024*1024*1024))
                return Evidence(bytes,false,"url-metadata")
        }
        return null
    }

    /** Prefer a verified server value to any provider hint or approximation. */
    fun best(primary:Evidence?,secondary:Evidence?):Evidence? = when {
        primary==null -> secondary
        secondary==null -> primary
        primary.exact && !secondary.exact -> primary
        secondary.exact && !primary.exact -> secondary
        else -> primary
    }

    /**
     * Combine independent approximations only when they are reasonably
     * consistent. A label supplied by the originating app carries more weight
     * than a bitrate extrapolation; neither can override an exact HTTP length.
     * Inconsistent observations are not averaged into a fabricated certainty.
     */
    fun reconcile(provider:Evidence?,probe:Evidence?):Evidence? {
        if(provider==null || probe==null)return provider ?: probe
        if(provider.exact || probe.exact)return best(provider,probe)
        val low=minOf(provider.bytes,probe.bytes).toDouble()
        val high=maxOf(provider.bytes,probe.bytes).toDouble()
        if(low<=0 || high/low>1.6)return provider
        val combined=provider.bytes.toDouble()*0.75+probe.bytes.toDouble()*0.25
        return Evidence(combined.roundToLong(),false,"combined-provider-probe")
    }

    /**
     * Round *display-only* approximations to intuitive MB buckets.
     * Ex: a provided 141 MB displays as ~140 MB; the download still receives
     * every byte until the server reaches EOF.
     */
    fun roundedForDisplay(bytes:Long):Long {
        if(bytes<=0L)return 0L
        val mb=1_000_000L
        val increment=when {
            bytes>=100*mb -> 10*mb
            bytes>=10*mb -> 5*mb
            bytes>=mb -> mb
            else -> return bytes
        }
        return ((bytes.toDouble()/increment).roundToLong().coerceAtLeast(1))*increment
    }

    fun dialogLabel(bytes:Long?,exact:Boolean):String = when {
        bytes==null || bytes<=0L -> "Tamanho a confirmar"
        exact -> "Tamanho confirmado"
        else -> "Tamanho aproximado"
    }
}
