package com.reivex.browser.medialibrary.metadata

import android.text.Html
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/** Preserve the legacy title variants and exact matching without restoring accounts or databases. */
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
                  season seasonYear startDate { year }
                  episodes averageScore
                }
              }
            }
        """.trimIndent()).put("variables", JSONObject().put("title", title))
        val response = read(ANILIST, body.toString(), "application/json")?.toString(Charsets.UTF_8)?.let(::JSONObject)
            ?: return null
        if ((response.optJSONArray("errors")?.length() ?: 0) > 0) throw IOException("AniList retornou uma falha de consulta.")
        return parseAniList(response, title, year, episodic)
    }

    suspend fun kitsu(title: String, year: Int?, episodic: Boolean): VideoMetadata? {
        val url = KITSU.newBuilder().addQueryParameter("filter[text]", title)
            .addQueryParameter("page[limit]", "8").addQueryParameter("include", "categories")
            .addQueryParameter("fields[anime]", "titles,canonicalTitle,abbreviatedTitles,startDate,subtype,episodeCount,slug,categories,ageRating,averageRating")
            .addQueryParameter("fields[categories]", "title").build()
        val response = read(url, null, "application/vnd.api+json")?.toString(Charsets.UTF_8)?.let(::JSONObject) ?: return null
        return parseKitsu(response, title, year, episodic)
    }

    companion object {
        private val ANILIST = "https://graphql.anilist.co/".toHttpUrl()
        private val KITSU = "https://kitsu.app/api/edge/anime".toHttpUrl()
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
                    ?: (entry.optJSONObject("startDate")?.optInt("year")?.takeIf { it in 1900..2200 })
                if (!sameAnime(title, year, episodic, alternatives, release, entry.optString("format"))) return@mapNotNull null
                VideoMetadata(display, release, stripDescription(entry.safeText("description")), entry.optJSONArray("genres").readNames(),
                    "AniList", "https://anilist.co/anime/$id", "Termos da API AniList",
                    episodeCount = entry.optInt("episodes").takeIf { it in 1..10_000 },
                    releaseSeason = seasons[entry.optString("season")]?.let { span -> if (release == null) span else "$span de $release" },
                    scorePercent = entry.optDouble("averageScore").takeIf { it in 0.0..100.0 })
            }.distinctBy { it.sourceUrl }.singleOrNull()
        }

        internal fun parseKitsu(root: JSONObject, title: String, year: Int?, episodic: Boolean): VideoMetadata? {
            val categories = root.optJSONArray("included").readObjects(64)
                .filter { it.optString("type") == "categories" }
                .mapNotNull { entry -> entry.optJSONObject("attributes").safeText("title")?.let { entry.optString("id") to it } }
                .toMap()
            return root.optJSONArray("data").readObjects().mapNotNull { entry ->
                val attributes = entry.optJSONObject("attributes") ?: return@mapNotNull null
                val id = entry.optString("id").takeIf { it.matches(idPattern) } ?: return@mapNotNull null
                if (attributes.optString("ageRating").equals("R18", true)) return@mapNotNull null
                val titles = attributes.optJSONObject("titles")
                val display = attributes.safeText("canonicalTitle") ?: titles.safeText("en_jp") ?: titles.safeText("en")
                    ?: return@mapNotNull null
                val localized = titles?.keys()?.asSequence()?.take(32)?.mapNotNull { titles.safeText(it) }?.toList().orEmpty()
                val alternatives = listOf(display) + localized + attributes.optJSONArray("abbreviatedTitles").readNames()
                val date = attributes.optString("startDate")
                val release = date.take(4).toIntOrNull()?.takeIf { it in 1900..2200 }
                if (!sameAnime(title, year, episodic, alternatives, release, attributes.optString("subtype"))) return@mapNotNull null
                val genres = entry.optJSONObject("relationships")?.optJSONObject("categories")?.optJSONArray("data")
                    .readObjects(24).mapNotNull { categories[it.optString("id")] }.distinct()
                val slug = attributes.optString("slug").takeIf { it.length <= 160 && it.matches(slugPattern) } ?: id
                val span = date.drop(5).take(2).toIntOrNull()?.let { month ->
                    when (month) { in 1..3 -> "Janeiro–março"; in 4..6 -> "Abril–junho";
                        in 7..9 -> "Julho–setembro"; in 10..12 -> "Outubro–dezembro"; else -> null }
                }
                VideoMetadata(display, release, null, genres,
                    "Kitsu", "https://kitsu.app/anime/$slug", "API pública Kitsu",
                    episodeCount = attributes.optInt("episodeCount").takeIf { it in 1..10_000 },
                    releaseSeason = span?.let { if (release == null) it else "$it de $release" },
                    scorePercent = attributes.optDouble("averageRating").takeIf { it in 0.0..100.0 })
            }.distinctBy { it.sourceUrl }.singleOrNull()
        }

        private fun sameAnime(title: String, year: Int?, episodic: Boolean, alternatives: List<String>, release: Int?, format: String): Boolean {
            if (year != null && year != release) return false
            if (episodic && format.uppercase(Locale.ROOT) == "MOVIE") return false
            return alternatives.any { normalizedCatalogTitle(it) == normalizedCatalogTitle(title) }
        }

        private fun JSONObject?.safeText(key: String): String? =
            this?.optString(key)?.take(24_000)?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

        private fun stripDescription(text: String?): String? = text?.let {
            Html.fromHtml(it, Html.FROM_HTML_MODE_COMPACT).toString().trim().take(4000).takeIf(String::isNotBlank)
        }

        private fun JSONArray?.readObjects(limit: Int = 12) =
            (0 until minOf(this?.length() ?: 0, limit)).mapNotNull { this?.optJSONObject(it) }

        private fun JSONArray?.readNames() =
            (0 until minOf(this?.length() ?: 0, 24)).mapNotNull { this?.optString(it)?.take(180)?.takeIf(String::isNotBlank) }
    }
}
