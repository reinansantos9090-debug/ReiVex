package com.reivex.browser.downloads

import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Resolves a Blogger video embed the page already loaded, without playback.
 * The player no longer exposes streams in HTML; current embeds return them
 * only from Blogger's internal batchexecute response. */
internal object BrowserBloggerResolver {
    data class Stream(val url: String, val quality: String, val estimatedBytes: Long? = null)

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS).followRedirects(true).build()

    fun isEmbed(url: String): Boolean = runCatching {
        val u = URI(url)
        u.scheme == "https" && u.host.orEmpty().lowercase() in setOf("blogger.com", "www.blogger.com") &&
            u.path == "/video.g" && !query(u.rawQuery, "token").isNullOrBlank()
    }.getOrDefault(false)

    suspend fun resolve(embedUrl: String, userAgent: String?, cookie: String?): List<Stream> =
        withContext(Dispatchers.IO) {
            if (!isEmbed(embedUrl)) return@withContext emptyList()
            val token = query(URI(embedUrl).rawQuery, "token") ?: return@withContext emptyList()
            val html = get(embedUrl, userAgent, cookie, "https://www.blogger.com/") ?: return@withContext emptyList()
            var streams = parseStreams(html)
            if (streams.isEmpty()) streams = rpc(token, html, userAgent, cookie)
            streams.distinctBy { it.url }
                .mapNotNull { probe(it, userAgent) }
                .sortedByDescending { qualityRank(it.quality) }
        }

    private fun get(url: String, ua: String?, cookie: String?, referer: String): String? = runCatching {
        val b = Request.Builder().url(url).header("Referer", referer)
            .header("Accept", "text/html,application/xhtml+xml,*/*")
        if (!ua.isNullOrBlank()) b.header("User-Agent", ua)
        if (!cookie.isNullOrBlank()) b.header("Cookie", cookie)
        client.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) null else r.body?.string()?.take(2_000_000)
        }
    }.getOrNull()

    private fun rpc(token: String, html: String, ua: String?, cookie: String?): List<Stream> {
        val sid = Regex(""""FdrFJe":"([^"]+)"""").find(html)?.groupValues?.get(1) ?: return emptyList()
        val bl = Regex(""""cfb2h":"([^"]+)"""").find(html)?.groupValues?.get(1) ?: return emptyList()
        val reqid = (System.currentTimeMillis() / 1000L) % 86400L
        val url = "https://www.blogger.com/_/BloggerVideoPlayerUi/data/batchexecute" +
            "?rpcids=WcwnYd&source-path=%2Fvideo.g&f.sid=${enc(sid)}&bl=${enc(bl)}" +
            "&hl=en-US&_reqid=$reqid&rt=c"
        val body = "f.req=%5B%5B%5B%22WcwnYd%22%2C%22%5B%5C%22$token%5C%22%2C%5C%22%5C%22%2C0%5D%22%2Cnull%2C%22generic%22%5D%5D%5D&"
        val text = runCatching {
            val b = Request.Builder().url(url)
                .post(body.toRequestBody("application/x-www-form-urlencoded;charset=UTF-8".toMediaType()))
                .header("Referer", "https://www.blogger.com/")
                .header("x-same-domain", "1").header("Accept", "*/*")
                .header("Accept-Language", "en-US,en;q=0.9")
            if (!ua.isNullOrBlank()) b.header("User-Agent", ua)
            if (!cookie.isNullOrBlank()) b.header("Cookie", cookie)
            client.newCall(b.build()).execute().use { r ->
                if (!r.isSuccessful) null else r.body?.string()?.take(2_000_000)
            }
        }.getOrNull() ?: return emptyList()
        return parseRpc(text).ifEmpty { parseGoogleVideo(text) }
    }

    internal fun parseStreams(html: String): List<Stream> {
        if (html.contains("errorContainer")) return emptyList()
        val section = html.substringAfter("\"streams\":[", "").substringBefore("]")
        if (section.isBlank()) return emptyList()
        return section.split("},").mapNotNull { item ->
            val raw = item.substringAfter("\"play_url\":\"", "").substringBefore("\"")
            if (raw.isBlank()) return@mapNotNull null
            val url = unescape(raw)
            val itag = Regex(""""format_id":\s*"?(\d+)""").find(item)?.groupValues?.get(1)
                ?: query(URI(url).rawQuery, "itag")
            stream(url, itag)
        }
    }

    internal fun parseRpc(text: String): List<Stream> {
        val start = text.indexOf("[[\\\"")
        if (start < 0) return emptyList()
        val tail = text.substring(start + 4)
        val end = tail.indexOf("]]]")
        if (end < 0) return emptyList()
        val inner = tail.substring(0, end)
        if (!inner.contains("https://")) return emptyList()
        return ("\\\"" + inner + "]").split("],[").mapNotNull { part ->
            val raw = part.substringAfter("\\\"", "").substringBefore("\\\"")
            if (raw.isBlank()) return@mapNotNull null
            val url = unescape(unescape(raw))
            val itag = Regex("""\[(\d+)]""").find(part)?.groupValues?.get(1)
                ?: runCatching { query(URI(url).rawQuery, "itag") }.getOrNull()
            stream(url, itag)
        }
    }

    internal fun parseGoogleVideo(text: String): List<Stream> {
        var decoded = text
        repeat(3) { decoded = unescape(decoded) }
        return Regex("""https://[^\s"'\\]+googlevideo\.com/videoplayback[^\s"'\\]*""")
            .findAll(decoded).mapNotNull { m ->
                val url = m.value.trimEnd(')', ']', '}', ',')
                stream(url, runCatching { query(URI(url).rawQuery, "itag") }.getOrNull())
            }.toList()
    }

    private fun stream(url: String, itag: String?): Stream? {
        val u = runCatching { URI(url) }.getOrNull() ?: return null
        if (u.scheme != "https" || !u.host.orEmpty().lowercase().endsWith("googlevideo.com") ||
            u.path != "/videoplayback") return null
        return Stream(url, quality(itag))
    }

    private fun probe(stream: Stream, ua: String?): Stream? = runCatching {
        val b = Request.Builder().url(stream.url).header("Range", "bytes=0-1")
            .header("Referer", "https://www.blogger.com/")
        if (!ua.isNullOrBlank()) b.header("User-Agent", ua)
        client.newCall(b.build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
            if ((r.code != 206 && r.code != 200) || !type.startsWith("video/")) null
            else {
                val total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    ?: r.header("Content-Length")?.toLongOrNull()?.takeIf { r.code == 200 }
                stream.copy(estimatedBytes = total?.takeIf { it > 0 })
            }
        }
    }.getOrNull()

    private fun quality(itag: String?) = when (itag) {
        "7" -> "240p"; "18" -> "360p"; "22" -> "720p"; "37" -> "1080p"
        else -> "Qualidade não informada"
    }
    private fun qualityRank(q: String) = q.removeSuffix("p").toIntOrNull() ?: 0
    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
    private fun query(raw: String?, key: String): String? = raw?.split('&')?.firstNotNullOfOrNull {
        val p = it.split('=', limit = 2)
        if (p[0] == key && p.size == 2) java.net.URLDecoder.decode(p[1], "UTF-8") else null
    }
    private fun unescape(raw: String): String = runCatching {
        JSONObject("{\"v\":\"" + raw.replace("\"", "\\\"") + "\"}").getString("v")
    }.getOrDefault(raw.replace("\\/", "/").replace("\\u0026", "&"))
}
