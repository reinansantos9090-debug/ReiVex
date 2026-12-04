package com.reivex.browser.medialibrary.metadata

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.text.Html
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class ClearedArtwork(val imageUrl: String, val page: String, val attribution: String, val license: String, val wide: Boolean = false)
internal data class MetadataCredit(val provider: String, val url: String, val license: String)
internal data class VideoMetadata(
    val title: String,
    val year: Int?,
    val description: String?,
    val genres: List<String>,
    val provider: String,
    val sourceUrl: String,
    val license: String,
    val seasonCount: Int? = null,
    val episodeCount: Int? = null,
    val artwork: ClearedArtwork? = null,
    val releaseSeason: String? = null,
    val scorePercent: Double? = null,
    val banner: ClearedArtwork? = null,
    val descriptionCredit: MetadataCredit? = null,
)

internal fun normalizedCatalogTitle(value: String): String = Normalizer.normalize(value.trim(), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
    .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

internal fun artworkLicense(label: String): String? {
    val license = label.trim().uppercase(Locale.ROOT).replace(Regex("\\s+"), " ")
    return when {
        license in setOf("CC0", "CC0 1.0", "CC0 1.0 UNIVERSAL") -> "CC0 1.0"
        license == "PUBLIC DOMAIN" -> "Domínio público"
        license.matches(Regex("CC BY(?:-SA)? (2\\.0|2\\.5|3\\.0|4\\.0)")) -> license
        else -> null
    }
}

internal class MediaMetadataDirectory(context: Context) {
    private val storage = context.applicationContext.getSharedPreferences("reivex.media.metadata.v1", Context.MODE_PRIVATE)
    private val anime = AnimeCatalog { url, body, accept -> fetch(url, accept = accept, jsonBody = body) }
    private val photoMemory = imageCache
    private val photoDisk = File(context.applicationContext.cacheDir, "verified-metadata-art")

    suspend fun find(localTitle: String, year: Int?, isSeries: Boolean): VideoMetadata? = withContext(Dispatchers.IO) {
        val title = localTitle.trim()
        val normalized = normalizedCatalogTitle(title)
        if (normalized.length !in 3..100 || title.any { it.isISOControl() || it == '/' || it == '\\' } ||
            title.contains("://") || Regex("(?i)\\.(mkv|mp4|avi|webm|mov|ts)$").containsMatchIn(title)) return@withContext null
        val key = MessageDigest.getInstance("SHA-256")
            .digest("$normalized|${year ?: 0}|$isSeries".toByteArray())
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
        val now = System.currentTimeMillis()
        val inMemory = animeCache.get(key)?.takeIf { it.deadline > SystemClock.elapsedRealtime() }
        if (inMemory?.metadata != null) return@withContext inMemory.metadata

        var failed = false
        suspend fun attempt(action: suspend () -> VideoMetadata?): VideoMetadata? = try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
            null
        }
        if (inMemory == null) {
            val animeResult = attempt { anime.anilist(title, year, isSeries) }
                ?: attempt { anime.kitsu(title, year, isSeries) }
            if (animeResult != null) {
                // Add only Commons assets whose independent reuse license was checked.
                val expectedYear = animeResult.year ?: year
                val wiki = attempt { wikidata(title, expectedYear) }
                val otherSynopsis = if (animeResult.description.isNullOrBlank()) withTimeoutOrNull(4_500L) {
                    attempt {
                        val show = if (isSeries) tvmaze(title, expectedYear) else null
                        if (!show?.description.isNullOrBlank()) show else ofdb(title, expectedYear, isSeries)
                    }
                } else null
                val result = animeResult.copy(artwork = wiki?.artwork, banner = wiki?.banner,
                    description = animeResult.description ?: otherSynopsis?.description,
                    descriptionCredit = otherSynopsis?.takeIf { !it.description.isNullOrBlank() }
                        ?.let { MetadataCredit(it.provider, it.sourceUrl, it.license) })
                animeCache.put(key, ShortCache(result, SystemClock.elapsedRealtime() + 10 * 60_000))
                return@withContext result
            }
            if (!failed) animeCache.put(key, ShortCache(null, SystemClock.elapsedRealtime() + 6 * 60_000))
        }

        val cached = runCatching { JSONObject(storage.getString(key, "{}") ?: "{}") }.getOrNull()
        val old = cached?.optJSONObject("value")?.let(::decode)
        if (cached != null && cached.optLong("expires") in (now + 1)..(now + CACHE_TTL)) return@withContext old
        val tv = if (isSeries) attempt { tvmaze(title, year) } else null
        val wiki = attempt { wikidata(title, tv?.year ?: year) }
        val movie = if (tv == null && wiki == null) attempt { ofdb(title, year, isSeries) } else null
        val found = tv?.copy(artwork = wiki?.artwork, banner = wiki?.banner) ?: wiki ?: movie
        val editor = storage.edit()
        if (storage.all.size >= 160) {
            storage.all.entries.sortedBy { (_, value) -> runCatching { JSONObject(value as String).optLong("expires") }.getOrDefault(0) }
                .take(30).forEach { editor.remove(it.key) }
        }
        if (!failed || found != null) editor.putString(key, JSONObject()
            .put("value", found?.let(::encode)).put("expires", now + if (found == null) NEGATIVE_TTL else CACHE_TTL).toString()).apply()
        // Expired copyright checks never carry over on failure. Text may remain useful offline.
        found ?: old?.copy(artwork = null, banner = null)
    }

    suspend fun artwork(offer: ClearedArtwork): Bitmap? = withContext(Dispatchers.IO) {
        val url = trustedUrl(offer.imageUrl, setOf("upload.wikimedia.org")) ?: return@withContext null
        photoMemory.get(url.toString())?.let { return@withContext it }
        val cacheKey = MessageDigest.getInstance("SHA-256").digest(url.toString().toByteArray())
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
        val diskEntry = File(photoDisk, cacheKey)
        val now = System.currentTimeMillis()
        val retained = runCatching {
            diskEntry.takeIf { it.isFile && it.length() in 1..ART_MAX_BYTES && now - it.lastModified() in 0..CACHE_TTL }
                ?.readBytes()
        }.getOrNull()
        val bytes = retained ?: fetch(url, ART_MAX_BYTES, "image/*") ?: return@withContext null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..2000 || bounds.outHeight !in 1..3000) return@withContext null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 800) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.also {
                photoMemory.put(url.toString(), it)
                if (retained == null) runCatching {
                    check(photoDisk.isDirectory || photoDisk.mkdirs())
                    val temporary = File.createTempFile("art-", ".tmp", photoDisk)
                    try {
                        temporary.writeBytes(bytes)
                        if (!temporary.renameTo(diskEntry)) return@runCatching
                        diskEntry.setLastModified(now)
                        val leftovers = photoDisk.listFiles().orEmpty().filter { entry -> entry.name.matches(diskKey) }
                            .sortedByDescending(File::lastModified)
                        var kept = 0L
                        leftovers.forEach { entry ->
                            kept += entry.length()
                            if (kept > (24L * 1024 * 1024)) entry.delete()
                        }
                    } finally { temporary.delete() }
                }
            }
    }

    private suspend fun tvmaze(title: String, year: Int?): VideoMetadata? {
        val url = "https://api.tvmaze.com/search/shows".toHttpUrl().newBuilder().addQueryParameter("q", title).build()
        val matches = array(fetch(url)).mapNotNull { it.optJSONObject("show") }.filter { show ->
            val actualYear = show.optString("premiered").take(4).toIntOrNull()
            normalizedCatalogTitle(show.optString("name")) == normalizedCatalogTitle(title) &&
                (year == null || actualYear == year)
        }
        val show = matches.singleOrNull() ?: return null
        val id = show.optLong("id").takeIf { it > 0 } ?: return null
        val page = trustedUrl(show.optString("url"), setOf("www.tvmaze.com", "tvmaze.com"))?.toString()
            ?: "https://www.tvmaze.com/shows/$id"
        val seasonsUrl = "https://api.tvmaze.com/shows/$id/seasons".toHttpUrl()
        val seasons = runCatching { array(fetch(seasonsUrl)) }.getOrElse {
            if (it is CancellationException) throw it
            emptyList()
        }
        val counts = seasons.map { it.optInt("episodeOrder", -1) }
        return VideoMetadata(show.getString("name"), show.optString("premiered").take(4).toIntOrNull(),
            visibleText(show.optString("summary")), strings(show.optJSONArray("genres")), "TVmaze", page,
            "CC BY-SA (termos da API)", seasons.size.takeIf { it > 0 },
            counts.sum().takeIf { counts.isNotEmpty() && counts.all { n -> n >= 0 } })
    }

    private suspend fun wikidata(title: String, year: Int?): VideoMetadata? {
        val result = document(fetch(wikidataUrl.newBuilder().addQueryParameter("action", "wbsearchentities")
            .addQueryParameter("search", title).addQueryParameter("format", "json").addQueryParameter("language", "en")
            .addQueryParameter("limit", "8").build())) ?: return null
        val ids = objects(result.optJSONArray("search")).filter {
            normalizedCatalogTitle(it.optString("label")) == normalizedCatalogTitle(title)
        }.map { it.optString("id") }.filter { it.matches(qid) }.distinct()
        if (ids.isEmpty()) return null
        val records = document(fetch(wikidataUrl.newBuilder().addQueryParameter("action", "wbgetentities")
            .addQueryParameter("ids", ids.joinToString("|")).addQueryParameter("props", "labels|descriptions|claims")
            .addQueryParameter("languages", "pt|en").addQueryParameter("format", "json").build()))
            ?.optJSONObject("entities") ?: return null
        val exact = ids.mapNotNull(records::optJSONObject).filter { entity ->
            val kinds = claims(entity, "P31").mapNotNull { (it as? JSONObject)?.optString("id") }
            kinds.any(mediaKinds::contains) && (year == null || year == wikiYear(entity))
        }
        val entity = exact.singleOrNull() ?: return null
        val id = entity.getString("id").takeIf { it.matches(qid) } ?: return null
        val description = wikiLocalized(entity.optJSONObject("descriptions"))
        val label = wikiLocalized(entity.optJSONObject("labels")) ?: title
        // Prefer the catalog's explicitly linked film poster, then licensed scene imagery.
        val files = (claims(entity, "P3383") + claims(entity, "P18")).filterIsInstance<String>().distinct().take(2)
        val images = files.mapNotNull { file ->
            try { commons(file) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        }
        val cover = images.firstOrNull { !it.wide } ?: images.firstOrNull()
        return VideoMetadata(label, wikiYear(entity), description, emptyList(), "Wikidata",
            "https://www.wikidata.org/wiki/$id", "CC0 1.0", artwork = cover, banner = images.firstOrNull { it.wide })
    }

    private suspend fun ofdb(title: String, year: Int?, isSeries: Boolean): VideoMetadata? {
        val type = if (isSeries) "tv_show" else "movie"
        val url = "https://ofdb.cc/api/node/$type".toHttpUrl().newBuilder().addQueryParameter("filter[title]", title)
            .addQueryParameter("page[limit]", "8").addQueryParameter("fields[node--$type]", "title,body,field_release_date,path")
            .build()
        val data = objects(document(fetch(url))?.optJSONArray("data")).mapNotNull { it.optJSONObject("attributes") }
        val result = data.singleOrNull {
            normalizedCatalogTitle(it.optString("title")) == normalizedCatalogTitle(title) &&
                (year == null || it.optString("field_release_date").take(4).toIntOrNull() == year)
        } ?: return null
        val alias = result.optJSONObject("path")?.optString("alias").orEmpty()
        val source = "https://ofdb.cc$alias".takeIf { alias.startsWith('/') && !alias.startsWith("//") } ?: "https://ofdb.cc/"
        val body = result.optJSONObject("body")
        return VideoMetadata(result.getString("title"), result.optString("field_release_date").take(4).toIntOrNull(),
            visibleText(body?.optString("summary").orEmpty()) ?: visibleText(body?.optString("value").orEmpty()),
            emptyList(), "OFDb", source, "ODbL 1.0")
    }

    private suspend fun commons(filename: String): ClearedArtwork? {
        if (filename.length !in 4..240 || filename.any { it.isISOControl() || it == '/' || it == '\\' }) return null
        val url = "https://commons.wikimedia.org/w/api.php".toHttpUrl().newBuilder()
            .addQueryParameter("action", "query").addQueryParameter("format", "json").addQueryParameter("formatversion", "2")
            .addQueryParameter("maxlag", "5").addQueryParameter("prop", "imageinfo").addQueryParameter("iiprop", "url|extmetadata")
            .addQueryParameter("iiurlwidth", "500").addQueryParameter("titles", "File:$filename").build()
        val info = document(fetch(url))?.optJSONObject("query")?.optJSONArray("pages")?.optJSONObject(0)
            ?.optJSONArray("imageinfo")?.optJSONObject(0) ?: return null
        val metadata = info.optJSONObject("extmetadata") ?: return null
        fun field(name: String) = visibleText(metadata.optJSONObject(name)?.optString("value").orEmpty())
        val license = artworkLicense(field("LicenseShortName").orEmpty()) ?: return null
        val restriction = field("Restrictions").orEmpty()
        if (restriction.isNotBlank()) return null
        val artist = field("Artist")?.take(200)
        if (license.startsWith("CC BY") && (artist.isNullOrBlank() ||
            trustedUrl(field("LicenseUrl").orEmpty(), setOf("creativecommons.org")) == null)) return null
        val image = trustedUrl(info.optString("thumburl"), setOf("upload.wikimedia.org")) ?: return null
        val page = trustedUrl(info.optString("descriptionurl"), setOf("commons.wikimedia.org")) ?: return null
        return ClearedArtwork(image.toString(), page.toString(), artist ?: "Wikimedia Commons", license,
            wide = info.optInt("width") > 0 && info.optInt("height") > 0 &&
                info.optInt("width").toDouble() / info.optInt("height") >= 1.5)
    }

    private suspend fun fetch(
        url: HttpUrl,
        limit: Long = 700_000,
        accept: String = "application/json",
        jsonBody: String? = null,
    ): ByteArray? = network.withLock {
        check(url.isHttps && url.port == 443 && url.host in hosts && url.username.isEmpty() && url.password.isEmpty())
        val now = SystemClock.elapsedRealtime()
        if (now < (cooldowns[url.host] ?: 0L)) throw IOException("Fonte aguardando limite de consultas.")
        val interval = if (url.host == "graphql.anilist.co") 2200L else 650L
        val pause = interval - (now - (lastQueries[url.host] ?: 0L))
        if (pause > 0) delay(pause)
        lastQueries[url.host] = SystemClock.elapsedRealtime()
        val builder = Request.Builder().url(url).header("Accept", accept).header("User-Agent",
            "ReiVex/0.2 (https://github.com/reinansantos9090-debug/ReiVex)")
        if (jsonBody != null) builder.post(jsonBody.toRequestBody("application/json".toMediaType()))
        val req = builder.build()
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(req)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (it.code == 404) return@use null
                            if (it.code == 429) {
                                val seconds = it.header("Retry-After")?.toLongOrNull()
                                    ?: it.header("X-RateLimit-Reset")?.toLongOrNull()?.let { value ->
                                        value - System.currentTimeMillis() / 1000
                                    } ?: 60
                                cooldowns[url.host] = SystemClock.elapsedRealtime() + seconds.coerceIn(5, 600) * 1000
                            }
                            if (!it.isSuccessful) throw IOException("Consulta indisponível (HTTP ${it.code}).")
                            val body = it.body ?: return@use null
                            if (body.contentLength() > limit) return@use null
                            val source = body.source()
                            if (source.request(limit + 1)) return@use null
                            source.readByteArray()
                        }
                    }
                    result.fold(continuation::resume, continuation::resumeWithException)
                }
            })
        }
    }

    private data class ShortCache(val metadata: VideoMetadata?, val deadline: Long)

    companion object {
        private val hosts = setOf("api.tvmaze.com", "www.wikidata.org", "commons.wikimedia.org", "upload.wikimedia.org", "ofdb.cc", "kitsu.app", "graphql.anilist.co")
        private val qid = Regex("Q[1-9][0-9]{0,12}")
        private val mediaKinds = setOf("Q11424", "Q5398426", "Q202866", "Q1259759", "Q506240")
        private val wikidataUrl = "https://www.wikidata.org/w/api.php".toHttpUrl()
        private val network = Mutex()
        private val lastQueries = HashMap<String, Long>()
        private val cooldowns = java.util.concurrent.ConcurrentHashMap<String, Long>()
        private val animeCache = LruCache<String, ShortCache>(48)
        private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).callTimeout(7, TimeUnit.SECONDS)
            .connectionPool(okhttp3.ConnectionPool(1, 30, TimeUnit.SECONDS)).build()
        private val imageCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
        private const val CACHE_TTL = 4L * 24 * 60 * 60 * 1000
        private val diskKey = Regex("[a-f0-9]{64}")
        private const val ART_MAX_BYTES = 1_500_000L
        private const val NEGATIVE_TTL = 12L * 60 * 60 * 1000
    }
}

private fun objects(array: JSONArray?): List<JSONObject> = (0 until minOf(array?.length() ?: 0, 32))
    .mapNotNull { array?.optJSONObject(it) }
private fun strings(array: JSONArray?): List<String> = (0 until minOf(array?.length() ?: 0, 24))
    .mapNotNull { array?.optString(it)?.take(80)?.takeIf(String::isNotBlank) }
private fun document(data: ByteArray?): JSONObject? = data?.toString(Charsets.UTF_8)?.let(::JSONObject)
private fun array(data: ByteArray?): List<JSONObject> = objects(data?.toString(Charsets.UTF_8)?.let(::JSONArray))
private fun visibleText(raw: String): String? = raw.take(24_000).takeIf { it.isNotBlank() && it != "null" }?.let {
    Html.fromHtml(it, Html.FROM_HTML_MODE_COMPACT).toString().trim().take(4_000).takeIf(String::isNotBlank)
}
private fun trustedUrl(raw: String, hosts: Set<String>): HttpUrl? = runCatching { raw.toHttpUrl() }.getOrNull()
    ?.takeIf { it.isHttps && it.host in hosts && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() }
private fun claims(entity: JSONObject, property: String): List<Any> = objects(entity.optJSONObject("claims")?.optJSONArray(property))
    .filter { it.optString("rank") != "deprecated" }.mapNotNull {
        it.optJSONObject("mainsnak")?.optJSONObject("datavalue")?.opt("value")
    }
private fun wikiLocalized(value: JSONObject?): String? = listOf("pt", "en").firstNotNullOfOrNull {
    value?.optJSONObject(it)?.optString("value")?.take(500)?.takeIf(String::isNotBlank)
}
private fun wikiYear(entity: JSONObject): Int? = claims(entity, "P577").mapNotNull {
    (it as? JSONObject)?.optString("time")?.removePrefix("+")?.take(4)?.toIntOrNull()
}.minOrNull()

private fun encode(value: VideoMetadata) = JSONObject().apply {
    put("title", value.title); put("year", value.year); put("summary", value.description); put("genres", JSONArray(value.genres))
    put("provider", value.provider); put("url", value.sourceUrl); put("license", value.license)
    put("seasons", value.seasonCount); put("episodes", value.episodeCount)
    value.artwork?.let { put("art", encodeArt(it)) }
    value.banner?.let { put("banner", encodeArt(it)) }
}
private fun decode(row: JSONObject): VideoMetadata? = runCatching {
    VideoMetadata(row.getString("title"), row.optInt("year").takeIf { it > 0 }, row.optString("summary").takeIf(String::isNotBlank),
        strings(row.optJSONArray("genres")), row.getString("provider"), row.getString("url"), row.getString("license"),
        row.optInt("seasons").takeIf { it > 0 }, row.optInt("episodes").takeIf { it > 0 },
        artwork = row.optJSONObject("art")?.let(::decodeArt), banner = row.optJSONObject("banner")?.let(::decodeArt))
}.getOrNull()


private fun encodeArt(art: ClearedArtwork) = JSONObject().put("url", art.imageUrl).put("page", art.page)
    .put("attribution", art.attribution).put("license", art.license).put("wide", art.wide)

private fun decodeArt(row: JSONObject) = ClearedArtwork(row.getString("url"), row.getString("page"),
    row.getString("attribution"), row.getString("license"), row.optBoolean("wide"))
