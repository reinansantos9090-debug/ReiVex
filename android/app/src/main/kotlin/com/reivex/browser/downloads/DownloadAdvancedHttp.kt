package com.reivex.browser.downloads

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Extra standards-aware metadata resolution. Never contacts arbitrary URLs
 * extracted from page content, never downloads a large file during inspection,
 * and never upgrades an estimate to a verified HTTP length.
 *
 * Strategies: 04 (416), 05 (suffix), 07 (multipart), 10 (Content-Location),
 * 12 (chunked completion), 14 (conditional ETag), 16 (documented vendor size),
 * 20 (bounded transient retry).
 */
internal object DownloadAdvancedHttp {
    private data class Entry(val size:Long,val etag:String,val timestamp:Long)
    private val cache=ConcurrentHashMap<String,Entry>()
    private const val CACHE_MS=120_000L
    private const val PREFIX_MAX=24_576

    fun unsatisfiedLength(code:Int, header:String?):Long? {
        if(code!=416)return null
        return Regex("""(?i)^bytes\s+\*/(\d+)$""").matchEntire(header.orEmpty().trim())
            ?.groupValues?.get(1)?.toLongOrNull()?.takeIf {it>0}
    }

    /** A single-range 206 is exact only when its body length matches the returned interval. */
    internal fun partialResponseTotal(contentLength:Long,contentRange:String?):Long? =
        DownloadHttp.range(contentRange)?.takeIf { range ->
            contentLength < 0L || contentLength == range.end - range.start + 1L
        }?.total

    fun vendorLength(headers:Map<String,String>):Long? {
        val lower=headers.mapKeys {it.key.lowercase(Locale.ROOT)}
        return listOf("x-goog-stored-content-length","x-ms-blob-content-length",
            "x-amz-meta-content-length","x-file-size","x-content-length",
            "x-original-content-length","x-object-size").firstNotNullOfOrNull {key ->
            lower[key]?.trim()?.toLongOrNull()?.takeIf {it>0L}
        }
    }

    /** Extract only MIME part headers, never read part bodies as filenames. */
    fun multipartTotal(prefix:ByteArray):Long? {
        if(prefix.size> PREFIX_MAX || prefix.isEmpty())return null
        val text=String(prefix,Charsets.ISO_8859_1)
        val ranges=Regex("""(?im)^Content-Range:\s*bytes\s+\d+-\d+/(\d+)\s*$""")
            .findAll(text).mapNotNull{it.groupValues[1].toLongOrNull()}.distinct().toList()
        return ranges.singleOrNull()?.takeIf {it>0}
    }

    fun resolveContentLocation(current:String,location:String?):String? {
        if(location.isNullOrBlank() || location.length>2048)return null
        return runCatching {
            val base=URL(current)
            val resolved=URL(base,location)
            if(!DownloadHttp.sameOrigin(base,resolved) || base.toString()==resolved.toString())
                return@runCatching null
            DownloadHttp.validateUrl(resolved.toString())
            resolved.toString()
        }.getOrNull()
    }

    fun chunkedCompleteLength(bytesRead:Long, reachedEof:Boolean):Long? =
        bytesRead.takeIf {reachedEof && it>0}

    private fun snapshot(c:HttpURLConnection):Map<String,String> =
        c.headerFields.mapNotNull { (key,values) ->
            key?.let { safe -> values?.firstOrNull()?.let { safe to it } }
        }.toMap()

    private fun looksLikeVideo(c:HttpURLConnection):Boolean {
        val mime=c.contentType.orEmpty().substringBefore(';').lowercase(Locale.ROOT)
        return !mime.startsWith("text/") && !mime.contains("mpegurl") &&
            !mime.contains("dash+xml") && !mime.contains("json") && !mime.contains("xml")
    }

    fun inspect(url:String,headers:Map<String,String>,cookieProvider:DownloadCookieProvider?=null,
        browserProfileBound:Boolean=false):DownloadSizeProbe.Result? {
        val original=runCatching {DownloadHttp.validateUrl(url)}.getOrNull()?:return null
        if(original.scheme !in setOf("http","https"))return null
        // Profile-bound responses can vary by private session even for the
        // same URL. Keep the legacy cache scoped to legacy requests only.
        val saved=if(browserProfileBound)null else
            cache[url]?.takeIf {System.currentTimeMillis()-it.timestamp in 0..CACHE_MS}
        var metadataName=DownloadResourceIdentity.bestName(null,url,null)
        val startedAt=System.nanoTime()
        val maxNanos=4_800_000_000L
        // Retry only once for temporary responses. Never retry 401/403.
        val phases=listOf("suffix" to "bytes=-1","multipart" to "bytes=0-0,-1",
            "unsatisfied" to "bytes=999999999999999999")
        for((phase,range) in phases) {
            if(System.nanoTime()-startedAt>=maxNanos)break
            var retries=0
            while(retries<2 && System.nanoTime()-startedAt<maxNanos) {
                retries++
                var c:HttpURLConnection?=null
                try {
                    c=DownloadHttp.connect(url,headers,0,null,probeRange=range,
                        conditionalEtag=if(phase=="suffix")saved?.etag else null,
                        connectTimeoutMs=1500,readTimeoutMs=1600,
                        redirectCookieProvider=effectiveDownloadCookieProvider(cookieProvider,browserProfileBound),
                        browserProfileBound=browserProfileBound)
                    val code=c.responseCode
                    if(code==304 && saved!=null)
                        return DownloadSizeProbe.Result(saved.size,true,"http-etag",metadataName)
                    if (code == 401 || code == 403) return null
                    if (code in setOf(408,429,500,502,503,504)) {
                        if (retries < 2) Thread.sleep(120L*retries)
                        continue
                    }
                    // A 416 may expose a range total, but its filename and
                    // vendor headers describe an error, not the file.
                    val fileResponse = code == 200 || code == 206
                    var length=unsatisfiedLength(code,c.getHeaderField("Content-Range"))
                    if (!fileResponse && length == null) break
                    if(!looksLikeVideo(c))break
                    if (fileResponse) {
                        val newName=DownloadResourceIdentity.bestName(null,c.url.toString(),c.contentType)
                        if(newName!=null)metadataName=newName
                    }
                    val vendor=if (fileResponse) vendorLength(snapshot(c)) else null
                    if(code==206 && length==null)
                        length=partialResponseTotal(
                            c.getHeaderFieldLong("Content-Length",-1),
                            c.getHeaderField("Content-Range"),
                        )
                    if(code==200 && !c.getHeaderField("Content-Encoding").orEmpty()
                            .let {it.isNotBlank() && !it.equals("identity",true)}) {
                        length=c.getHeaderFieldLong("Content-Length",-1).takeIf{it>0}
                    }
                    if(code==206 && c.contentType.orEmpty()
                            .startsWith("multipart/byteranges",ignoreCase=true) &&
                        c.getHeaderFieldLong("Content-Length",0) in 1..PREFIX_MAX) {
                        val buffer=ByteArray(PREFIX_MAX)
                        var read=0
                        c.inputStream.use { stream ->
                            while(read<PREFIX_MAX) {
                                val n=stream.read(buffer,read,PREFIX_MAX-read)
                                if(n<0)break
                                read+=n
                            }
                        }
                        if(read>0)length=multipartTotal(buffer.copyOf(read))
                    }
                    if(length!=null && length>0) {
                        val tag=c.getHeaderField("ETag").orEmpty()
                        if(tag.startsWith("\"") && tag.length<=256) {
                            if(cache.size>120)cache.clear()
                            if(!browserProfileBound)cache[url]=Entry(length,tag,System.currentTimeMillis())
                        }
                        return DownloadSizeProbe.Result(length,true,"http-"+phase,metadataName)
                    }
                    // A vendor header may refer to a stored/encoded object
                    // instead of this HTTP representation. Never prefer it
                    // over a real Content-Length / Content-Range.
                    if(vendor!=null)
                        return DownloadSizeProbe.Result(vendor,false,"http-vendor",metadataName)
                    if(phase=="suffix") {
                        resolveContentLocation(c.url.toString(),c.getHeaderField("Content-Location"))
                            ?.let { other ->
                                // Only a same-origin HEAD, and only if it is a different
                                // representation URI. Never forward cross-origin credentials.
                                var alternate:HttpURLConnection?=null
                                try {
                                    val response=DownloadHttp.connect(other,headers,0,null,
                                        credentialOrigin=url,method="HEAD",
                                        connectTimeoutMs=1500,readTimeoutMs=1500,
                                        redirectCookieProvider=effectiveDownloadCookieProvider(cookieProvider,browserProfileBound),
                                        browserProfileBound=browserProfileBound)
                                    alternate=response
                                    val alternateLength=DownloadSizeProbe.directLength(
                                        response.responseCode,
                                        response.getHeaderFieldLong("Content-Length",-1),
                                        response.getHeaderField("Content-Range"),
                                        response.getHeaderField("Content-Encoding"),response.contentType)
                                    if(alternateLength!=null)
                                        return DownloadSizeProbe.Result(alternateLength,true,
                                            "http-content-location",metadataName)
                                } catch(_:Exception){} finally {alternate?.disconnect()}
                            }
                    }
                    if(code !in setOf(408,429,500,502,503,504))break
                } catch(_:java.io.IOException) {
                    if(retries>=2)break
                } finally {c?.disconnect()}
                if(retries<2)Thread.sleep(120L*retries)
            }
        }
        return null
    }
}
