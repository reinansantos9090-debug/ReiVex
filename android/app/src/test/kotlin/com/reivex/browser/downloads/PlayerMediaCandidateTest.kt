package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)

class PlayerMediaCandidateTest {
    private fun episode(url: String="https://cdn.example/asset?id=1")=PlayerMediaCandidate(url,"https://player.example/watch","frame",1440.0,1920,1080,640.0,360.0,"video",0)
    @Test fun acceptsPlayerBackedExtensionlessEpisode() {assertTrue(PlayerMediaCandidate.eligible(episode()))}
    @Test fun rejectsReportedAnimatedBannerAndPreRoll() {
        assertFalse(PlayerMediaCandidate.eligible(episode("https://cdn.example/728x90.webm").copy(duration=2.517,width=728,height=90)))
        assertFalse(PlayerMediaCandidate.eligible(episode().copy(duration=30.0)))
        assertFalse(PlayerMediaCandidate.eligible(episode("https://cdn.example/ads/video.mp4")))
    }
    @Test fun rejectsAResourceWithAnotherDuration() {
        assertFalse(PlayerMediaCandidate.durationMatches(1440.0,2.517))
        assertFalse(PlayerMediaCandidate.durationMatches(1440.0,180.0))
        assertTrue(PlayerMediaCandidate.durationMatches(1440.0,1439.7))
    }
    @Test fun requiresVisiblePlayerAndSupportedEvidence() {
        assertFalse(PlayerMediaCandidate.eligible(episode().copy(renderedWidth=120.0,renderedHeight=60.0)))
        assertFalse(PlayerMediaCandidate.eligible(episode().copy(source="network")))
        assertFalse(PlayerMediaCandidate.eligible(episode().copy(duration=Double.NaN)))
    }

    @Test fun acceptsRecentlyUsedShortPortraitAndSmallPlayers() {
        val played = episode().copy(duration=8.0, width=1080, height=1920,
            renderedWidth=90.0, renderedHeight=160.0, userEngaged=true)
        assertEquals(2, PlayerMediaCandidate.confidence(played))
        assertTrue(PlayerMediaCandidate.eligible(played))
        assertFalse(PlayerMediaCandidate.eligible(played.copy(userEngaged=false)))
        assertFalse(PlayerMediaCandidate.eligible(played.copy(renderedWidth=40.0)))
        assertFalse(PlayerMediaCandidate.eligible(played.copy(url="https://cdn.example/preroll/ad.mp4")))
    }

    @Test fun persistedEvidenceRemainsValidAfterSensitiveUrlsAreRemoved() {
        val saved = episode().evidence().apply {
            remove("url")
            remove("page")
        }
        val restored = PlayerMediaCandidate.parseStoredEvidence(saved)
        val evidence = requireNotNull(restored)
        assertEquals(1440.0, evidence.duration, 0.0)
        assertEquals(1920, evidence.width)
        assertEquals(1080, evidence.height)
        assertFalse(saved.has("url"))
        assertFalse(saved.has("page"))
        assertTrue(PlayerMediaCandidate.dimensionsMatch(evidence, 1920, 1080, 0))
    }

    @Test fun persistedEvidenceRejectsInvalidMeasurementsAndUnsupportedSources() {
        val good = episode().evidence().apply { remove("url"); remove("page") }
        assertNull(PlayerMediaCandidate.parseStoredEvidence(
            org.json.JSONObject(good.toString()).put("duration", -1.0)
        ))
        assertNull(PlayerMediaCandidate.parseStoredEvidence(
            org.json.JSONObject(good.toString()).put("source", "network")
        ))
        assertNull(PlayerMediaCandidate.parseStoredEvidence(
            org.json.JSONObject(good.toString()).put("renderedWidth", 0.0)
        ))
    }

    @Test fun shortMediaCannotMatchAnUnrelatedShortAdOrWrongOrientation() {
        val played = episode().copy(duration=8.0, width=1080, height=1920, userEngaged=true)
        assertTrue(PlayerMediaCandidate.durationMatches(8.0, 7.7))
        assertFalse(PlayerMediaCandidate.durationMatches(8.0, 2.5))
        assertFalse(PlayerMediaCandidate.durationMatches(0.0, 0.0))
        assertTrue(PlayerMediaCandidate.dimensionsMatch(played, 540, 960, 0))
        assertTrue(PlayerMediaCandidate.dimensionsMatch(played, 1920, 1080, 90))
        assertFalse(PlayerMediaCandidate.dimensionsMatch(played, 1920, 1080, 0))
    }
}
