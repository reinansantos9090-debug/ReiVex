package com.reivex.browser.medialibrary.metadata

import android.text.Html
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/** Preserve exact title matching, use AniList first, and consult Kitsu only for missing catalog fields. */
internal class AnimeCatalog(
    private val read: suspend (HttpUrl, String?, String) -> ByteArray?,
) {
    suspend fun anilist(title: String, year: Int?, episodic: Boolean): VideoMetadata? {
        val body = JSONObject().put("query", """
            query MetadataLookup(${'$'}title: String!) {
              Page(perPage: 8) {
                media(type: ANIME, search: ${'$'}title, isAdult: false) {
                  id title { romaji english native }
                  synonyms format description(asHtml: false) genres
                  season seasonYear startDate { year month day } endDate { year month day }
                  episodes averageScore coverImage { medium large extraLarge } bannerImage
                }
              }
            }
        """.trimIndent()).put("variables", JSONObject().put("title", title))
        val response = read(ANILIST, body.toString(), "application/json")?.toString(Charsets.UTF_8)?.let(::JSONObject)
            ?: return null
        if ((response.optJSONArray("errors")?.length() ?: 0) > 0) throw IOException("AniList retornou uma falha de consulta.")
        return parseAniList(response, title, year, episodic)
    }

    suspend fun kitsu(title: String, year: Int?, episodic: Boolean, localEpisode: Int? = null): VideoMetadata? {
        val url = KITSU.newBuilder().addQueryParameter("filter[text]", title)
            .addQueryParameter("page[limit]", "8").addQueryParameter("include", "categories")
            .addQueryParameter("fields[anime]", "titles,canonicalTitle,abbreviatedTitles,description,synopsis,posterImage,coverImage,startDate,endDate,subtype,episodeCount,episodeLength,slug,categories,ageRating,averageRating,nsfw")
            .addQueryParameter("fields[categories]", "title").build()
        val response = read(url, null, "application/vnd.api+json")?.toString(Charsets.UTF_8)?.let(::JSONObject)
            ?: return null
        val match = parseKitsuMatch(response, title, year, episodic) ?: return null
        if (!episodic || localEpisode == null || localEpisode !in 1..10_000) return match.metadata

        // Fetch only the bounded page around this local episode, never a catalog-wide episode list.
        val offset = ((localEpisode - 1) / KITSU_EPISODE_LIMIT) * KITSU_EPISODE_LIMIT
        val episodesUrl = KITSU.newBuilder().addPathSegment(match.id).addPathSegment("episodes")
            .addQueryParameter("page[limit]", KITSU_EPISODE_LIMIT.toString())
            .addQueryParameter("page[offset]", offset.toString()).addQueryParameter("sort", "number")
            .addQueryParameter("fields[episodes]", "seasonNumber,number,canonicalTitle,airdate,length")
            .build()
        val episodes = read(episodesUrl, null, "application/vnd.api+json")
            ?.toString(Charsets.UTF_8)?.let(::JSONObject)?.let(::parseKitsuEpisodes).orEmpty()
        return match.metadata.copy(episodeDetails = episodes, episodePageOffset = offset)
    }

    companion object {
        private val ANILIST = "https://graphql.anilist.co/".toHttpUrl()
        private val KITSU = "https://kitsu.app/api/edge/anime".toHttpUrl()
        private const val KITSU_EPISODE_LIMIT = 20
        private val idPattern = Regex("[1-9][0-9]{0,9}")
        private val slugPattern = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")
        private val seasons = mapOf("WINTER" to "Janeiro–março", "SPRING" to "Abril–junho",
            "SUMMER" to "Julho–setembro", "FALL" to "Outubro–dezembro")

        internal fun parseAniList(root: JSONObject, title: String, year: Int?, episodic: Boolean): VideoMetadata? {
            val rows = root.optJSONObject("data")?.optJSONObject("Page")?.optJSONArray("media")
            return rows.readObjects().mapNotNull { entry ->
                val id = entry.optInt("id").takeIf { it > 0 } ?: return@mapNotNull null
                val titles = entry.optJSONObject("title")
                val display = titles.safeText("romaji") ?: titles.safeText("english") ?: titles.safeText("native") ?: return@mapNotNull null
                val alternatives = listOfNotNull(titles.safeText("romaji"), titles.safeText("english"), titles.safeText("native")) +
                    entry.optJSONArray("synonyms").readNames()
                val release = entry.optInt("seasonYear").takeIf { it in 1900..2200 }
                    ?: entry.optJSONObject("startDate")?.optInt("year")?.takeIf { it in 1900..2200 }
                if (!sameAnime(title, year, episodic, alternatives, release, entry.optString("format"))) return@mapNotNull null
                val sourceUrl = "https://anilist.co/anime/$id"
                val description = stripDescription(entry.safeText("description"))
                val cover = entry.optJSONObject("coverImage")
                val catalogArtwork = listOf("medium", "large", "extraLarge")
                    .firstNotNullOfOrNull { cover.safeText(it) }
                    ?.let { trustedCatalogArtwork(it, sourceUrl, "AniList") }
                val catalogBanner = entry.safeText("bannerImage")
                    ?.let { trustedCatalogArtwork(it, sourceUrl, "AniList", wide = true) }
                VideoMetadata(
                    title = display,
                    year = release,
                    description = description,
                    genres = entry.optJSONArray("genres").readNames(),
                    provider = "AniList",
                    sourceUrl = sourceUrl,
                    sourceLabel = "Proveniência do catálogo",
                    episodeCount = entry.optInt("episodes").takeIf { it in 1..10_000 },
                    releaseSeason = seasons[entry.optString("season")]?.let { span -> if (release == null) span else "$span de $release" },
                    scorePercent = entry.optDouble("averageScore").takeIf { it in 0.0..100.0 },
                    descriptionCredit = description?.let { MetadataCredit("AniList", sourceUrl, "Catálogo AniList") },
                    catalogArtwork = catalogArtwork,
                    catalogBanner = catalogBanner,
                    premiereDate = catalogDate(entry.optJSONObject("startDate")),
                    finaleDate = catalogDate(entry.optJSONObject("endDate")),
                )
            }.distinctBy { it.sourceUrl }.singleOrNull()
        }

        internal fun parseKitsu(root: JSONObject, title: String, year: Int?, episodic: Boolean): VideoMetadata? =
            parseKitsuMatch(root, title, year, episodic)?.metadata

        private data class KitsuMatch(val id: String, val metadata: VideoMetadata)

        private fun parseKitsuMatch(root: JSONObject, title: String, year: Int?, episodic: Boolean): KitsuMatch? {
            val categories = root.optJSONArray("included").readObjects(64)
                .filter { it.optString("type") == "categories" }
                .mapNotNull { entry -> entry.optJSONObject("attributes").safeText("title")?.let { entry.optString("id") to it } }
                .toMap()
            return root.optJSONArray("data").readObjects().mapNotNull { entry ->
                val attributes = entry.optJSONObject("attributes") ?: return@mapNotNull null
                val id = entry.optString("id").takeIf { it.matches(idPattern) } ?: return@mapNotNull null
                if (attributes.optString("ageRating").equals("R18", true) || attributes.optBoolean("nsfw")) return@mapNotNull null
                val titles = attributes.optJSONObject("titles")
                val display = attributes.safeText("canonicalTitle") ?: titles.safeText("en_jp") ?: titles.safeText("en")
                    ?: return@mapNotNull null
                val localized = titles?.keys()?.asSequence()?.take(32)?.mapNotNull { titles.safeText(it) }?.toList().orEmpty()
                val alternatives = listOf(display) + localized + attributes.optJSONArray("abbreviatedTitles").readNames()
                val startDate = attributes.optString("startDate")
                val release = startDate.take(4).toIntOrNull()?.takeIf { it in 1900..2200 }
                if (!sameAnime(title, year, episodic, alternatives, release, attributes.optString("subtype"))) return@mapNotNull null
                val genres = entry.optJSONObject("relationships")?.optJSONObject("categories")?.optJSONArray("data")
                    .readObjects(24).mapNotNull { categories[it.optString("id")] }.distinct()
                val slug = attributes.optString("slug").takeIf { it.length <= 160 && it.matches(slugPattern) } ?: id
                val sourceUrl = "https://kitsu.app/anime/$slug"
                val month = startDate.drop(5).take(2).toIntOrNull()
                val span = month?.let {
                    when (it) { in 1..3 -> "Janeiro–março"; in 4..6 -> "Abril–junho";
                        in 7..9 -> "Julho–setembro"; in 10..12 -> "Outubro–dezembro"; else -> null }
                }
                val description = stripDescription(attributes.safeText("description") ?: attributes.safeText("synopsis"))
                val poster = attributes.optJSONObject("posterImage")
                val cover = attributes.optJSONObject("coverImage")
                val catalogArtwork = listOf("medium", "large", "small", "original", "tiny")
                    .firstNotNullOfOrNull { poster.safeText(it) }
                    ?.let { trustedCatalogArtwork(it, sourceUrl, "Kitsu") }
                val catalogBanner = listOf("small", "tiny", "large", "original")
                    .firstNotNullOfOrNull { cover.safeText(it) }
                    ?.let { trustedCatalogArtwork(it, sourceUrl, "Kitsu", wide = true) }
                val metadata = VideoMetadata(
                    title = display,
                    year = release,
                    description = description,
                    genres = genres,
                    provider = "Kitsu",
                    sourceUrl = sourceUrl,
                    sourceLabel = "Proveniência do catálogo",
                    episodeCount = attributes.optInt("episodeCount").takeIf { it in 1..10_000 },
                    releaseSeason = span?.let { if (release == null) it else "$it de $release" },
                    scorePercent = attributes.optString("averageRating").toDoubleOrNull()?.takeIf { it in 0.0..100.0 },
                    descriptionCredit = description?.let { MetadataCredit("Kitsu", sourceUrl, "Catálogo Kitsu") },
                    catalogArtwork = catalogArtwork,
                    catalogBanner = catalogBanner,
                    premiereDate = validIsoDate(startDate),
                    finaleDate = validIsoDate(attributes.optString("endDate")),
                    episodeLengthMinutes = attributes.optInt("episodeLength").takeIf { it in 1..600 },
                )
                KitsuMatch(id, metadata)
            }.distinctBy { it.metadata.sourceUrl }.singleOrNull()
        }

        internal fun parseKitsuEpisodes(root: JSONObject): List<CatalogEpisode> = root.optJSONArray("data")
            .readObjects(KITSU_EPISODE_LIMIT).mapNotNull { episode ->
                val attributes = episode.optJSONObject("attributes") ?: return@mapNotNull null
                val number = attributes.optInt("number").takeIf { it in 1..10_000 } ?: return@mapNotNull null
                CatalogEpisode(
                    number = number,
                    title = attributes.safeText("canonicalTitle")?.take(180),
                    seasonNumber = attributes.optInt("seasonNumber").takeIf { it in 1..100 },
                    airDate = validIsoDate(attributes.optString("airDate").ifBlank { attributes.optString("airdate") }),
                    lengthMinutes = attributes.optInt("length").takeIf { it in 1..600 },
                )
            }.distinctBy { it.seasonNumber to it.number }

        private fun sameAnime(title: String, year: Int?, episodic: Boolean, alternatives: List<String>, release: Int?, format: String): Boolean {
            if (year != null && year != release) return false
            if (episodic && format.uppercase(Locale.ROOT) == "MOVIE") return false
            return alternatives.any { normalizedCatalogTitle(it) == normalizedCatalogTitle(title) }
        }

        private fun JSONObject?.safeText(key: String): String? =
            this?.optString(key)?.take(24_000)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

        private fun stripDescription(text: String?): String? = text?.let {
            Html.fromHtml(it, Html.FROM_HTML_MODE_COMPACT).toString().trim().take(4_000).takeIf(String::isNotBlank)
        }

        private fun catalogDate(value: JSONObject?): String? {
            val year = value?.optInt("year")?.takeIf { it in 1900..2200 } ?: return null
            val month = value.optInt("month").takeIf { it in 1..12 }
            val day = value.optInt("day").takeIf { it in 1..31 }
            return when {
                month == null -> "%04d".format(Locale.ROOT, year)
                day == null -> "%04d-%02d".format(Locale.ROOT, year, month)
                else -> "%04d-%02d-%02d".format(Locale.ROOT, year, month, day)
            }
        }

        private fun validIsoDate(raw: String): String? = raw.take(10).takeIf {
            it.matches(Regex("(?:19|20|21|22)[0-9]{2}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12][0-9]|3[01])"))
        }

        private fun JSONArray?.readObjects(limit: Int = 12) =
            (0 until minOf(this?.length() ?: 0, limit)).mapNotNull { this?.optJSONObject(it) }

        private fun JSONArray?.readNames() =
            (0 until minOf(this?.length() ?: 0, 24)).mapNotNull { this?.optString(it)?.take(180)?.takeIf(String::isNotBlank) }
    }
}
