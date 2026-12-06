package com.reivex.browser.downloads.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformTranslationPolicyTest {
    @Test fun normalizesSelectedLanguageTags() {
        assertEquals("en-US", PlatformTranslationPolicy.normalizeLanguageTag("en-us"))
        assertEquals("zh-Hant-TW", PlatformTranslationPolicy.normalizeLanguageTag("zh-Hant-TW"))
        assertNull(PlatformTranslationPolicy.normalizeLanguageTag(""))
        assertNull(PlatformTranslationPolicy.normalizeLanguageTag("und"))
        assertNull(PlatformTranslationPolicy.normalizeLanguageTag("???"))
    }

    @Test fun matchesOnlyTheExplicitSourceAndTargetPair() {
        val pairs = listOf(
            PlatformLanguagePair("en", "es", PlatformPairReadiness.ON_DEVICE),
            PlatformLanguagePair("en-US", "fr-FR", PlatformPairReadiness.AVAILABLE_TO_DOWNLOAD),
            PlatformLanguagePair("fr-FR", "en-US", PlatformPairReadiness.DOWNLOADING),
        )

        assertEquals(
            PlatformPairReadiness.ON_DEVICE,
            PlatformTranslationPolicy.selectPair(pairs, "en", "es"),
        )
        assertEquals(
            PlatformPairReadiness.AVAILABLE_TO_DOWNLOAD,
            PlatformTranslationPolicy.selectPair(pairs, "en-us", "fr-fr"),
        )
        assertEquals(
            PlatformPairReadiness.DOWNLOADING,
            PlatformTranslationPolicy.selectPair(pairs, "fr-FR", "en-US"),
        )
        assertNull(PlatformTranslationPolicy.selectPair(pairs, "es", "en"))
        assertNull(PlatformTranslationPolicy.selectPair(pairs, "en", "en"))
        assertNull(PlatformTranslationPolicy.selectPair(pairs, "en-US", "fr"))
    }

    @Test fun modelsNotOnDeviceAreNotReportedAsReady() {
        val pairs = listOf(
            PlatformLanguagePair("en", "pt", PlatformPairReadiness.AVAILABLE_TO_DOWNLOAD),
            PlatformLanguagePair("en", "de", PlatformPairReadiness.DOWNLOADING),
            PlatformLanguagePair("en", "it", PlatformPairReadiness.NOT_AVAILABLE),
        )

        assertEquals(
            PlatformPairReadiness.AVAILABLE_TO_DOWNLOAD,
            PlatformTranslationPolicy.selectPair(pairs, "en", "pt"),
        )
        assertEquals(
            PlatformPairReadiness.DOWNLOADING,
            PlatformTranslationPolicy.selectPair(pairs, "en", "de"),
        )
        assertEquals(
            PlatformPairReadiness.NOT_AVAILABLE,
            PlatformTranslationPolicy.selectPair(pairs, "en", "it"),
        )
    }

    @Test fun translationBatchLimitBoundsTheFullDomSnapshot() {
        val batchSize = PlatformTranslationPolicy.MAX_BATCH_SIZE
        val batches = (0 until BrowserTranslationPolicy.MAX_NODES).toList().chunked(batchSize)

        assertTrue(batchSize > 0)
        assertTrue(batches.all { it.size <= batchSize })
        assertEquals(
            (BrowserTranslationPolicy.MAX_NODES + batchSize - 1) / batchSize,
            batches.size,
        )
    }
}
