package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadAdvancedSettingsTest {
    @Test fun settingsDoNotCreateAQueueDelayUntilTheUserEnablesIt() {
        assertEquals(0L, advancedQueueStart(1_000L, 0))
        assertEquals(61_000L, advancedQueueStart(1_000L, 1))
        assertEquals(86_401_000L, advancedQueueStart(1_000L, 4_000))
        assertFalse(AdvancedDownloadFlag.RANGE_WINDOW.default)
        assertFalse(AdvancedDownloadFlag.OKHTTP.default)
        assertTrue(AdvancedDownloadFlag.CONVERT_TS.default)
    }

    @Test fun filtersKeepAtLeastOneKnownChoiceAndRetainStableIds() {
        assertEquals(setOf(AdvancedDownloadFilter.ALL), advancedDownloadFilters(setOf("unknown")))
        assertEquals(setOf(AdvancedDownloadFilter.FAILED, AdvancedDownloadFilter.SCHEDULED),
            advancedDownloadFilters(setOf("FAILED", "SCHEDULED", "retired")))
    }

    @Test fun importedRulesAreDomainOnlyNeverCosmeticsOrScripts() {
        assertEquals(setOf("tracker.example", "ads.example", "media.example"), BrowserCustomHosts.parse(
            "0.0.0.0 TRACKER.EXAMPLE ads.example # ad hosts\n||media.example^\n127.0.0.1 localhost\n" +
                "https://bad.example/script.js\n||bad.example^$" + "script\n@@||allowed.example^\nexample.org##.ad"))
    }

    @Test fun subtitleEvidenceCannotBePromotedFromAnHtmlLandingPage() {
        val link = BrowserMediaOption("https://media.example/en.vtt", "https://player.example/", "frame",
            "English", "subtitle", "subtitle-track")
        assertTrue(BrowserMediaOption.eligible(link))
        assertFalse(BrowserMediaOption.eligible(link.copy(url = "https://media.example/index.html")))
        assertFalse(BrowserMediaOption.eligible(link.copy(format = "video")))
    }
}
