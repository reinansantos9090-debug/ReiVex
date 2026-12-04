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
/** Catalog artwork is shown with its source; the catalog record does not prove an image reuse license. */
internal data class CatalogArtwork(val imageUrl: String, val page: String, val provider: String, val wide: Boolean = false)
internal data class MetadataCredit(val provider: String, val url: String, val sourceLabel: String)
internal data class CatalogEpisode(
    val number: Int,
    val title: String?,
    val seasonNumber: Int?,
    val airDate: String?,
    val lengthMinutes: Int?,
)
private data class CachedImage(val bitmap: Bitmap, val deadline: Long)
internal data class VideoMetadata(
    val title: String,
    val year: Int?,
    val description: String?,
    val genres: List<String>,
    val provider: String,
    val sourceUrl: String,
    val sourceLabel: String,
    val seasonCount: Int? = null,
    val episodeCount: Int? = null,
    val artwork: ClearedArtwork? = null,
    val releaseSeason: String? = null,
    val scorePercent: Double? = null,
    val banner: ClearedArtwork? = null,
    val descriptionCredit: MetadataCredit? = null,
    val catalogArtwork: CatalogArtwork? = null,
    val catalogBanner: CatalogArtwork? = null,
    val supplementalCredit: MetadataCredit? = null,
    val episodeDetails: List<CatalogEpisode> = emptyList(),
    val premiereDate: String? = null,
    val finaleDate: String? = null,
    val episodeLengthMinutes: Int? = null,
    val episodePageOffset: Int? = null,
)

internal fun normalizedCatalogTitle(value: String): String = Normalizer.normalize(value.trim(), Normalizer.Form.NFD)
    .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
    .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

internal fun needsKitsuSupplement(metadata: VideoMetadata, episodeDetailsRequested: Boolean = false): Boolean =
    metadata.description.isNullOrBlank() || metadata.genres.isEmpty() || metadata.episodeCount == null ||
        metadata.scorePercent == null || metadata.releaseSeason == null || metadata.catalogArtwork == null ||
        metadata.catalogBanner == null || metadata.premiereDate == null || metadata.finaleDate == null ||
        (episodeDetailsRequested && metadata.episodeDetails.isEmpty())

internal fun mergeCatalogSupplement(primary: VideoMetadata, secondary: VideoMetadata?): VideoMetadata {
    if (secondary == null) return primary
    val contributed = (primary.year == null && secondary.year != null) ||
        (primary.description.isNullOrBlank() && !secondary.description.isNullOrBlank()) ||
        (primary.genres.isEmpty() && secondary.genres.isNotEmpty()) ||
        (primary.episodeCount == null && secondary.episodeCount != null) ||
        (primary.releaseSeason == null && secondary.releaseSeason != null) ||
        (primary.scorePercent == null && secondary.scorePercent != null) ||
        (primary.catalogArtwork == null && secondary.catalogArtwork != null) ||
        (primary.catalogBanner == null && secondary.catalogBanner != null) ||
        (primary.episodeDetails.isEmpty() && secondary.episodeDetails.isNotEmpty()) ||
        (primary.premiereDate == null && secondary.premiereDate != null) ||
        (primary.finaleDate == null && secondary.finaleDate != null) ||
        (primary.episodeLengthMinutes == null && secondary.episodeLengthMinutes != null)
    return primary.copy(
        year = primary.year ?: secondary.year,
        description = primary.description ?: secondary.description,
        genres = primary.genres.ifEmpty { secondary.genres },
        episodeCount = primary.episodeCount ?: secondary.episodeCount,
        releaseSeason = primary.releaseSeason ?: secondary.releaseSeason,
        scorePercent = primary.scorePercent ?: secondary.scorePercent,
        catalogArtwork = primary.catalogArtwork ?: secondary.catalogArtwork,
        catalogBanner = primary.catalogBanner ?: secondary.catalogBanner,
        descriptionCredit = primary.descriptionCredit ?: secondary.descriptionCredit,
        supplementalCredit = if (contributed)
            MetadataCredit(secondary.provider, secondary.sourceUrl, "Dados complementares do catálogo")
        else primary.supplementalCredit,
        episodeDetails = primary.episodeDetails.ifEmpty { secondary.episodeDetails },
        premiereDate = primary.premiereDate ?: secondary.premiereDate,
        finaleDate = primary.finaleDate ?: secondary.finaleDate,
        episodeLengthMinutes = primary.episodeLengthMinutes ?: secondary.episodeLengthMinutes,
        episodePageOffset = secondary.episodePageOffset ?: primary.episodePageOffset,
    )
}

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
    private val catalogPhotoDisk = File(context.applicationContext.cacheDir, "catalog-metadata-art")

    suspend fun find(localTitle: String, year: Int?, isSeries: Boolean, localEpisode: Int? = null): VideoMetadata? = withContext(Dispatchers.IO) {
        val title = localTitle.trim()
        val normalized = normalizedCatalogTitle(title)
        if (normalized.length !in 3..100 || title.any { it.isISOControl() || it == '/' || it == '\\' } ||
            title.contains("://") || Regex("(?i)\\.(mkv|mp4|avi|webm|mov|ts)$").containsMatchIn(title)) return@withContext null
        val episodePage = localEpisode?.takeIf { it in 1..10_000 }?.let { ((it - 1) / 20) * 20 } ?: -1
        val key = MessageDigest.getInstance("SHA-256")
            .digest("$normalized|${year ?: 0}|$isSeries|$episodePage".toByteArray())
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
            val primary = attempt { anime.anilist(title, year, isSeries) }
            val secondary = if (primary == null || needsKitsuSupplement(primary, episodeDetailsRequested = episodePage >= 0)) {
                attempt { anime.kitsu(title, year, isSeries, localEpisode?.takeIf { it in 1..10_000 }) }
            } else null
            val animeResult = primary?.let { mergeCatalogSupplement(it, secondary) } ?: secondary
            if (animeResult != null) {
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
                    descriptionCredit = animeResult.descriptionCredit
                        ?: otherSynopsis?.takeIf { !it.description.isNullOrBlank() }
                            ?.let { MetadataCredit(it.provider, it.sourceUrl, it.sourceLabel) })
                animeCache.put(key, ShortCache(result, SystemClock.elapsedRealtime() + ANIME_METADATA_TTL))
                return@withContext result
            }
            if (!failed) animeCache.put(key, ShortCache(null, SystemClock.elapsedRealtime() + ANIME_NEGATIVE_TTL))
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
            .put("value", found?.let(::encode)).put("expires", now + if (found == null) FALLBACK_NEGATIVE_TTL else CACHE_TTL).toString()).apply()
        // Expired copyright checks never carry over on failure. Text may remain useful offline.
        found ?: old?.copy(artwork = null, banner = null)
    }

    suspend fun artwork(offer: ClearedArtwork): Bitmap? = withContext(Dispatchers.IO) {
        val url = trustedUrl(offer.imageUrl, setOf("upload.wikimedia.org")) ?: return@withContext null
        loadArtwork(url, photoDisk, CACHE_TTL)
    }

    suspend fun artwork(offer: CatalogArtwork): Bitmap? = withContext(Dispatchers.IO) {
        val url = trustedCatalogImageUrl(offer) ?: return@withContext null
        loadArtwork(url, catalogPhotoDisk, CATALOG_ART_TTL)
    }

    private suspend fun loadArtwork(url: HttpUrl, disk: File, ttl: Long): Bitmap? {
        val memoryImage = photoMemory.get(url.toString())
        if (memoryImage != null) {
            if (memoryImage.deadline > SystemClock.elapsedRealtime()) return memoryImage.bitmap
            photoMemory.remove(url.toString())
        }
        val cacheKey = MessageDigest.getInstance("SHA-256").digest(url.toString().toByteArray())
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
        val diskEntry = File(disk, cacheKey)
        val now = System.currentTimeMillis()
        runCatching {
            disk.listFiles().orEmpty().filter { entry ->
                entry.name.matches(diskKey) &&
                    (entry.length() !in 1..ART_MAX_BYTES || now - entry.lastModified() !in 0..ttl)
            }.forEach { it.delete() }
        }
        val retained = runCatching {
            if (!diskEntry.isFile) null else {
                val age = now - diskEntry.lastModified()
                if (diskEntry.length() in 1..ART_MAX_BYTES && age in 0..ttl) diskEntry.readBytes()
                else { diskEntry.delete(); null }
            }
        }.getOrNull()
        val bytes = retained ?: fetch(url, ART_MAX_BYTES, "image/*") ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..2000 || bounds.outHeight !in 1..3000) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 800) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?.also {
                photoMemory.put(url.toString(), CachedImage(it, SystemClock.elapsedRealtime() + ttl))
                if (retained == null) runCatching {
                    check(disk.isDirectory || disk.mkdirs())
                    val temporary = File.createTempFile("art-", ".tmp", disk)
                    try {
                        temporary.writeBytes(bytes)
                        if (!temporary.renameTo(diskEntry)) return@runCatching
                        diskEntry.setLastModified(now)
                        val leftovers = disk.listFiles().orEmpty().filter { entry -> entry.name.matches(diskKey) }
                            .sortedByDescending(File::lastModified)
                        var kept = 0L
                        leftovers.forEach { entry ->
                            if (now - entry.lastModified() !in 0..ttl) entry.delete()
                            else {
                                kept += entry.length()
                                if (kept > (24L * 1024 * 1024)) entry.delete()
                            }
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
            counts.sum().takeIf { counts.isNotEmpty() && counts.all { n -> n >= 0 } },
            descriptionCredit = show.optString("summary").takeIf(String::isNotBlank)
                ?.let { MetadataCredit("TVmaze", page, "CC BY-SA (atribuição)") })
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
        val page = "https://www.wikidata.org/wiki/$id"
        return VideoMetadata(label, wikiYear(entity), description, emptyList(), "Wikidata",
            page, "CC0 1.0", artwork = cover, banner = images.firstOrNull { it.wide },
            descriptionCredit = description?.let { MetadataCredit("Wikidata", page, "CC0 1.0") })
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
        val description = visibleText(body?.optString("summary").orEmpty()) ?: visibleText(body?.optString("value").orEmpty())
        return VideoMetadata(result.getString("title"), result.optString("field_release_date").take(4).toIntOrNull(),
            description, emptyList(), "OFDb", source, "ODbL 1.0",
            descriptionCredit = description?.let { MetadataCredit("OFDb", source, "ODbL 1.0") })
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
        private val hosts = setOf("api.tvmaze.com", "www.wikidata.org", "commons.wikimedia.org", "upload.wikimedia.org",
            "ofdb.cc", "kitsu.app", "media.kitsu.app", "media.kitsu.io", "graphql.anilist.co", "s4.anilist.co")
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
        private val imageCache = object : LruCache<String, CachedImage>(12 * 1024 * 1024) {
            override fun sizeOf(key: String, value: CachedImage) = value.bitmap.byteCount
        }
        internal const val ANIME_METADATA_TTL = 30L * 60 * 1000
        internal const val ANIME_NEGATIVE_TTL = 6L * 60 * 1000
        internal const val CATALOG_ART_TTL = 24L * 60 * 60 * 1000
        private const val CACHE_TTL = 4L * 24 * 60 * 60 * 1000
        private const val FALLBACK_NEGATIVE_TTL = 12L * 60 * 60 * 1000
        private val diskKey = Regex("[a-f0-9]{64}")
        private const val ART_MAX_BYTES = 1_500_000L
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

internal fun trustedCatalogArtwork(raw: String, page: String, provider: String, wide: Boolean = false): CatalogArtwork? {
    val imageHosts = when (provider) {
        "AniList" -> setOf("s4.anilist.co")
        "Kitsu" -> setOf("media.kitsu.app", "media.kitsu.io")
        else -> return null
    }
    val pageHosts = when (provider) {
        "AniList" -> setOf("anilist.co")
        "Kitsu" -> setOf("kitsu.app")
        else -> return null
    }
    val image = trustedUrl(raw, imageHosts) ?: return null
    val pageUrl = trustedUrl(page, pageHosts) ?: return null
    if (provider == "Kitsu" && !Regex("^/anime/(?:poster_images|cover_images)/[1-9][0-9]*/[^/]+$")
            .matches(image.encodedPath)) return null
    return CatalogArtwork(image.toString(), pageUrl.toString(), provider, wide)
}

private fun trustedCatalogImageUrl(offer: CatalogArtwork): HttpUrl? =
    trustedCatalogArtwork(offer.imageUrl, offer.page, offer.provider, offer.wide)?.imageUrl?.let {
        runCatching { it.toHttpUrl() }.getOrNull()
    }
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
    put("provider", value.provider); put("url", value.sourceUrl); put("sourceLabel", value.sourceLabel)
    put("seasons", value.seasonCount); put("episodes", value.episodeCount)
    put("releaseSeason", value.releaseSeason); put("score", value.scorePercent)
    put("premiereDate", value.premiereDate); put("finaleDate", value.finaleDate)
    put("episodeLengthMinutes", value.episodeLengthMinutes); put("episodePageOffset", value.episodePageOffset)
    value.artwork?.let { put("art", encodeArt(it)) }
    value.banner?.let { put("banner", encodeArt(it)) }
    value.catalogArtwork?.let { put("catalogArt", encodeCatalogArt(it)) }
    value.catalogBanner?.let { put("catalogBanner", encodeCatalogArt(it)) }
    value.descriptionCredit?.let { put("descriptionCredit", encodeCredit(it)) }
    value.supplementalCredit?.let { put("supplementalCredit", encodeCredit(it)) }
    if (value.episodeDetails.isNotEmpty()) put("episodeDetails", JSONArray().apply {
        value.episodeDetails.take(20).forEach { episode ->
            put(JSONObject().put("number", episode.number).put("title", episode.title)
                .put("seasonNumber", episode.seasonNumber).put("airDate", episode.airDate)
                .put("lengthMinutes", episode.lengthMinutes))
        }
    })
}
private fun decode(row: JSONObject): VideoMetadata? = runCatching {
    VideoMetadata(row.getString("title"), row.optInt("year").takeIf { it > 0 }, row.optString("summary").takeIf(String::isNotBlank),
        strings(row.optJSONArray("genres")), row.getString("provider"), row.getString("url"),
        row.optString("sourceLabel").takeIf(String::isNotBlank) ?: row.optString("license"),
        row.optInt("seasons").takeIf { it > 0 }, row.optInt("episodes").takeIf { it > 0 },
        artwork = row.optJSONObject("art")?.let(::decodeArt), releaseSeason = row.optString("releaseSeason").takeIf(String::isNotBlank),
        scorePercent = row.optDouble("score").takeIf { it in 0.0..100.0 },
        banner = row.optJSONObject("banner")?.let(::decodeArt),
        descriptionCredit = row.optJSONObject("descriptionCredit")?.let(::decodeCredit),
        catalogArtwork = row.optJSONObject("catalogArt")?.let(::decodeCatalogArt),
        catalogBanner = row.optJSONObject("catalogBanner")?.let(::decodeCatalogArt),
        supplementalCredit = row.optJSONObject("supplementalCredit")?.let(::decodeCredit),
        episodeDetails = objects(row.optJSONArray("episodeDetails")).take(20).mapNotNull { episode ->
            val number = episode.optInt("number").takeIf { it in 1..10_000 } ?: return@mapNotNull null
            CatalogEpisode(number, episode.optString("title").takeIf(String::isNotBlank),
                episode.optInt("seasonNumber").takeIf { it in 1..100 },
                episode.optString("airDate").takeIf(String::isNotBlank),
                episode.optInt("lengthMinutes").takeIf { it in 1..600 })
        }, premiereDate = row.optString("premiereDate").takeIf(String::isNotBlank),
        finaleDate = row.optString("finaleDate").takeIf(String::isNotBlank),
        episodeLengthMinutes = row.optInt("episodeLengthMinutes").takeIf { it in 1..600 },
        episodePageOffset = row.optInt("episodePageOffset").takeIf { it >= 0 })
}.getOrNull()


private fun encodeArt(art: ClearedArtwork) = JSONObject().put("url", art.imageUrl).put("page", art.page)
    .put("attribution", art.attribution).put("license", art.license).put("wide", art.wide)

private fun decodeArt(row: JSONObject) = ClearedArtwork(row.getString("url"), row.getString("page"),
    row.getString("attribution"), row.getString("license"), row.optBoolean("wide"))

private fun encodeCatalogArt(art: CatalogArtwork) = JSONObject().put("url", art.imageUrl)
    .put("page", art.page).put("provider", art.provider).put("wide", art.wide)
private fun decodeCatalogArt(row: JSONObject) = trustedCatalogArtwork(
    row.getString("url"), row.getString("page"), row.getString("provider"), row.optBoolean("wide"))
private fun encodeCredit(credit: MetadataCredit) = JSONObject().put("provider", credit.provider)
    .put("url", credit.url).put("sourceLabel", credit.sourceLabel)
private fun decodeCredit(row: JSONObject) = MetadataCredit(row.getString("provider"), row.getString("url"), row.getString("sourceLabel"))
