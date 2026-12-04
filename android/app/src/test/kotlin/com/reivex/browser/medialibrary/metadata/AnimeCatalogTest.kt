package com.reivex.browser.medialibrary.metadata

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.json.JSONArray

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AnimeCatalogTest {
    @Test fun anilistUsesExactLocalizedAliasAndReturnsVerifiedMetadataFields() {
        val input = JSONObject("""{"data":{"Page":{"media":[
            {"id":12,"title":{"romaji":"Aoi Sora","english":"Blue Sky"},"synonyms":["Céu Azul"],
            "format":"TV","description":"<b>Resumo</b>","genres":["Drama"],"season":"SPRING",
            "seasonYear":2021,"episodes":13,"averageScore":81},
            {"id":13,"title":{"english":"Blue Sky Another Story"},"format":"TV","seasonYear":2021}
        ]}}}""")
        val record = requireNotNull(AnimeCatalog.parseAniList(input, "Ceu Azul", 2021, true))
        assertEquals("AniList", record.provider)
        assertEquals("Resumo", record.description)
        assertEquals(13, record.episodeCount)
        assertEquals(listOf("Drama"), record.genres)
        assertEquals(81.0, record.scorePercent!!, 0.001)
        assertEquals("Abril–junho de 2021", record.releaseSeason)
        assertNull(record.artwork)
        assertNull(AnimeCatalog.parseAniList(input, "Blue Sky", 2020, true))
    }

    @Test fun ambiguousAniListMatchesAreNotAutomaticallyAttached() {
        val input = JSONObject("""{"data":{"Page":{"media":[
            {"id":12,"title":{"english":"Example"},"format":"TV","seasonYear":2010},
            {"id":13,"title":{"english":"Example"},"format":"TV","seasonYear":2020}
        ]}}}""")
        assertNull(AnimeCatalog.parseAniList(input, "Example", null, true))
        assertEquals("https://anilist.co/anime/13", AnimeCatalog.parseAniList(input, "Example", 2020, true)?.sourceUrl)
    }

    @Test fun kitsuReadsDescriptionImagesDatesRatingAndAssociatedCategoryAsCatalogProvenance() {
        val input = JSONObject("""{"data":[{"id":"123","attributes":{"canonicalTitle":"Demo","startDate":"2024-11-10",
            "endDate":"2025-02-03","subtype":"TV","episodeCount":10,"episodeLength":24,"slug":"demo",
            "synopsis":"<p>Synopsis fallback</p>","averageRating":"86.42","ageRating":"PG",
            "posterImage":{"medium":"https://media.kitsu.app/anime/poster_images/123/medium.jpg"},
            "coverImage":{"small":"https://media.kitsu.app/anime/cover_images/123/small.jpg"}},
            "relationships":{"categories":{"data":[{"id":"8"}]}}}],
            "included":[{"id":"8","type":"categories","attributes":{"title":"Drama"}}]}""")
        val record = requireNotNull(AnimeCatalog.parseKitsu(input, "Demo", 2024, true))
        assertEquals("https://kitsu.app/anime/demo", record.sourceUrl)
        assertEquals("Proveniência do catálogo", record.sourceLabel)
        assertEquals(86.42, record.scorePercent!!, 0.001)
        assertEquals(listOf("Drama"), record.genres)
        assertEquals("Synopsis fallback", record.description)
        assertEquals("Kitsu", record.descriptionCredit?.provider)
        assertEquals("https://media.kitsu.app/anime/poster_images/123/medium.jpg", record.catalogArtwork?.imageUrl)
        assertEquals("Kitsu", record.catalogArtwork?.provider)
        assertEquals(true, record.catalogBanner?.wide)
        assertNull(record.artwork)
        assertNull(record.banner)
        assertEquals("Outubro–dezembro de 2024", record.releaseSeason)
        assertEquals("2024-11-10", record.premiereDate)
        assertEquals("2025-02-03", record.finaleDate)
        assertEquals(24, record.episodeLengthMinutes)
    }

    @Test fun anilistCatalogArtworkUsesTheProviderHostAndKeepsTheSourceSeparateFromCommons() {
        val input = JSONObject("""{"data":{"Page":{"media":[
            {"id":17,"title":{"english":"Demo"},"format":"TV","season":"WINTER","seasonYear":2024,
             "description":"Catalog synopsis","genres":["Drama"],"episodes":12,"averageScore":80,
             "coverImage":{"medium":"https://s4.anilist.co/file/cover.jpg"},
             "bannerImage":"https://s4.anilist.co/file/banner.jpg"}
        ]}}}""")
        val record = requireNotNull(AnimeCatalog.parseAniList(input, "Demo", 2024, true))
        assertEquals("https://anilist.co/anime/17", record.sourceUrl)
        assertEquals("AniList", record.descriptionCredit?.provider)
        assertEquals("AniList", record.catalogArtwork?.provider)
        assertEquals(true, record.catalogBanner?.wide)
        assertNull(record.artwork)
        assertNull(record.banner)
    }

    @Test fun catalogArtworkAcceptsOnlyKnownHttpsHostsAndKitsuImagePaths() {
        assertEquals("Kitsu", trustedCatalogArtwork(
            "https://media.kitsu.app/anime/poster_images/123/medium.jpg",
            "https://kitsu.app/anime/demo", "Kitsu")?.provider)
        assertEquals("AniList", trustedCatalogArtwork(
            "https://s4.anilist.co/file/cover.jpg", "https://anilist.co/anime/17", "AniList")?.provider)
        for (bad in listOf(
            "http://media.kitsu.app/anime/poster_images/123/medium.jpg",
            "https://evil.example/anime/poster_images/123/medium.jpg",
            "https://media.kitsu.app/not-anime/123/image.jpg",
            "https://user:pass@media.kitsu.app/anime/poster_images/123/medium.jpg",
        )) assertNull(bad, trustedCatalogArtwork(bad, "https://kitsu.app/anime/demo", "Kitsu"))
        assertNull(trustedCatalogArtwork("https://s4.anilist.co/file/cover.jpg", "http://anilist.co/anime/17", "AniList"))
    }

    @Test fun episodeParsingKeepsOnlyReportedSeasonNumbersAndCapsOnePageAtTwenty() {
        val rows = JSONArray()
        repeat(21) { index ->
            rows.put(JSONObject().put("id", "${index + 1}").put("type", "episodes").put("attributes", JSONObject()
                .put("number", index + 1).put("seasonNumber", if (index < 10) 1 else 2)
                .put("canonicalTitle", "Episode ${index + 1}").put("airdate", "2024-01-01").put("length", 24)))
        }
        rows.put(JSONObject().put("id", "99").put("type", "episodes").put("attributes", JSONObject()
            .put("number", 99).put("canonicalTitle", "Unknown season")))
        val episodes = AnimeCatalog.parseKitsuEpisodes(JSONObject().put("data", rows))
        assertEquals(20, episodes.size)
        assertEquals(listOf(1, 2), episodes.mapNotNull { it.seasonNumber }.distinct())
        assertEquals("Episode 1", episodes.first().title)
        assertEquals(24, episodes.first().lengthMinutes)
        assertEquals("2024-01-01", episodes.first().airDate)
        val camelCaseAirDate = AnimeCatalog.parseKitsuEpisodes(JSONObject("""{"data":[{"attributes":{"number":1,"airDate":"2024-01-02"}}]}"""))
        assertEquals("2024-01-02", camelCaseAirDate.single().airDate)
        val unknownSeason = AnimeCatalog.parseKitsuEpisodes(JSONObject("""{"data":[{"attributes":{"number":7}}]}"""))
        assertNull(unknownSeason.single().seasonNumber)
    }

    @Test fun kitsuRequestsOnlyOneSmallTitleMatchAndOneBoundedEpisodePage() = runBlocking {
        val requests = mutableListOf<HttpUrl>()
        val animeBody = """{"data":[{"id":"123","attributes":{"canonicalTitle":"Demo","startDate":"2024-01-02",
            "subtype":"TV","episodeCount":1,"slug":"demo","ageRating":"PG","averageRating":"80"},
            "relationships":{"categories":{"data":[]}}}]}""".toByteArray()
        val episodeBody = """{"data":[{"id":"25","attributes":{"number":25,"seasonNumber":1,"canonicalTitle":"Pilot","airdate":"2024-01-01"}}]}""".toByteArray()
        val client = AnimeCatalog { url, _, _ ->
            requests += url
            if (url.encodedPath.endsWith("/episodes")) episodeBody else animeBody
        }
        val result = requireNotNull(client.kitsu("Demo", 2024, true, localEpisode = 25))
        assertEquals(2, requests.size)
        val search = requests[0]
        assertEquals("kitsu.app", search.host)
        assertEquals("/api/edge/anime", search.encodedPath)
        assertEquals("Demo", search.queryParameter("filter[text]"))
        assertEquals("8", search.queryParameter("page[limit]"))
        assertEquals("categories", search.queryParameter("include"))
        assertFalse(search.query.orEmpty().contains("token", ignoreCase = true))
        val episodes = requests[1]
        assertEquals("/api/edge/anime/123/episodes", episodes.encodedPath)
        assertEquals("20", episodes.queryParameter("page[limit]"))
        assertEquals("20", episodes.queryParameter("page[offset]"))
        assertEquals("number", episodes.queryParameter("sort"))
        assertEquals("seasonNumber,number,canonicalTitle,airdate,length", episodes.queryParameter("fields[episodes]"))
        assertEquals("Pilot", result.episodeDetails.single().title)
        assertEquals("2024-01-01", result.episodeDetails.single().airDate)
        assertEquals(20, result.episodePageOffset)
    }

    @Test fun catalogAndNegativeResultsUseDifferentShortLocalCacheWindows() {
        assertEquals(30L * 60 * 1000, MediaMetadataDirectory.ANIME_METADATA_TTL)
        assertEquals(6L * 60 * 1000, MediaMetadataDirectory.ANIME_NEGATIVE_TTL)
        assertEquals(24L * 60 * 60 * 1000, MediaMetadataDirectory.CATALOG_ART_TTL)
        assertTrue(MediaMetadataDirectory.ANIME_NEGATIVE_TTL < MediaMetadataDirectory.ANIME_METADATA_TTL)
        assertTrue(MediaMetadataDirectory.ANIME_METADATA_TTL < MediaMetadataDirectory.CATALOG_ART_TTL)
    }

    @Test fun completeAniListRecordDoesNotNeedKitsuAndSupplementOnlyFillsMissingFacts() {
        val aniArt = requireNotNull(trustedCatalogArtwork(
            "https://s4.anilist.co/file/cover.jpg", "https://anilist.co/anime/17", "AniList"))
        val complete = VideoMetadata("Demo", 2024, "AniList synopsis", listOf("Drama"), "AniList",
            "https://anilist.co/anime/17", "Proveniência do catálogo", episodeCount = 12,
            releaseSeason = "Winter 2024", scorePercent = 80.0, catalogArtwork = aniArt,
            catalogBanner = aniArt.copy(wide = true), premiereDate = "2024-01-01", finaleDate = "2024-03-01")
        assertFalse(needsKitsuSupplement(complete))

        val partial = complete.copy(catalogArtwork = null)
        assertTrue(needsKitsuSupplement(partial))
        val kitsuArt = requireNotNull(trustedCatalogArtwork(
            "https://media.kitsu.app/anime/poster_images/123/medium.jpg",
            "https://kitsu.app/anime/demo", "Kitsu"))
        val kitsu = VideoMetadata("Demo", 2024, "Kitsu synopsis", listOf("Action"), "Kitsu",
            "https://kitsu.app/anime/demo", "Proveniência do catálogo", episodeCount = 10,
            releaseSeason = "2024", scorePercent = 90.0, catalogArtwork = kitsuArt)
        val merged = mergeCatalogSupplement(partial, kitsu)
        assertEquals("AniList", merged.provider)
        assertEquals("AniList synopsis", merged.description)
        assertEquals(12, merged.episodeCount)
        assertEquals(80.0, merged.scorePercent!!, 0.001)
        assertEquals("Kitsu", merged.catalogArtwork?.provider)
        assertEquals("Kitsu", merged.supplementalCredit?.provider)
        val missingAniListCount = mergeCatalogSupplement(partial.copy(episodeCount = null), kitsu)
        assertEquals(10, missingAniListCount.episodeCount)
    }
}
