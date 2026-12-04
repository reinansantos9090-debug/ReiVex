package com.reivex.browser.medialibrary.metadata

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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

    @Test fun kitsuReadsOnlyFactualFieldsAndAssociatedCategory() {
        val input = JSONObject("""{"data":[{"id":"123","attributes":{"canonicalTitle":"Demo","startDate":"2024-11-10",
            "subtype":"TV","episodeCount":10,"slug":"demo","synopsis":"Not used","averageRating":"86.42"},
            "relationships":{"categories":{"data":[{"id":"8"}]}}}],
            "included":[{"id":"8","type":"categories","attributes":{"title":"Drama"}}]}""")
        val record = requireNotNull(AnimeCatalog.parseKitsu(input, "Demo", 2024, true))
        assertEquals("https://kitsu.app/anime/demo", record.sourceUrl)
        assertEquals(86.42, record.scorePercent!!, 0.001)
        assertEquals(listOf("Drama"), record.genres)
        assertNull(record.description)
        assertNull(record.banner)
    }
}
