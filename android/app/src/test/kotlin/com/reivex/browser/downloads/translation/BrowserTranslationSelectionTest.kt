package com.reivex.browser.downloads.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserTranslationSelectionTest {
    @Test fun sourceSuggestionRequiresValidSupportedDocumentLanguage() {
        assertEquals("en", BrowserTranslationUiPolicy.suggestedSource("en", listOf("en", "es")))
        assertEquals("", BrowserTranslationUiPolicy.suggestedSource("pt_BR", listOf("en", "es")))
        assertEquals("", BrowserTranslationUiPolicy.suggestedSource("invalid_tag", listOf("en", "es")))
    }

    @Test fun ptBrIsPreferredWhenReadyAndUserCanChooseAnotherTarget() {
        val pairs = listOf(
            PlatformLanguagePair("en", "pt-BR", PlatformPairReadiness.ON_DEVICE),
            PlatformLanguagePair("en", "fr", PlatformPairReadiness.ON_DEVICE),
            PlatformLanguagePair("es", "pt-BR", PlatformPairReadiness.AVAILABLE_TO_DOWNLOAD),
        )
        assertEquals("pt-BR", BrowserTranslationUiPolicy.suggestedTarget(pairs, "en"))
        assertTrue(pairs.any { it.targetTag == "fr" })
        assertEquals("", BrowserTranslationUiPolicy.suggestedTarget(pairs, "es"))
    }

    @Test fun translateButtonRequiresReadyPairAndIdleState() {
        val ready = BrowserTranslationUiState(
            sourceTag = "en", targetTag = "pt-BR",
            availability = PlatformTranslationAvailability.Ready,
        )
        assertTrue(BrowserTranslationUiPolicy.canTranslate(ready))
        assertFalse(BrowserTranslationUiPolicy.canTranslate(ready.copy(translating = true)))
        assertFalse(BrowserTranslationUiPolicy.canTranslate(ready.copy(checking = true)))
        assertFalse(BrowserTranslationUiPolicy.canTranslate(ready.copy(
            availability = PlatformTranslationAvailability.DownloadRequired(null),
        )))
        assertFalse(BrowserTranslationUiPolicy.canTranslate(ready.copy(targetTag = "en")))
    }

    @Test fun staleTabProfileNavigationPrivateOrLoadingStateCannotApply() {
        val request = BrowserTranslationRequest("tab-a", "profile-1", "https://example.test/", 7)
        assertTrue(BrowserTranslationUiPolicy.canApply(request, request, false, false, true))
        assertFalse(BrowserTranslationUiPolicy.canApply(request, request.copy(tabId = "tab-b"), false, false, true))
        assertFalse(BrowserTranslationUiPolicy.canApply(request, request.copy(profileId = "profile-2"), false, false, true))
        assertFalse(BrowserTranslationUiPolicy.canApply(request, request.copy(pageEpoch = 8), false, false, true))
        assertFalse(BrowserTranslationUiPolicy.canApply(request, request, true, false, true))
        assertFalse(BrowserTranslationUiPolicy.canApply(request, request, false, true, true))
        assertFalse(BrowserTranslationUiPolicy.canApply(request, request, false, false, false))
    }
}
