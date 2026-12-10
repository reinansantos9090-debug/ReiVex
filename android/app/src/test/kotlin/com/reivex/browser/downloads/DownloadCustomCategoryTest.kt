package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadCustomCategoryTest {
    private val id = "75a0bb49-199a-4f3a-9d55-26576c371e09"
    private val other = "e3cfcb00-0ce0-4d23-9c95-88903303a69d"
    private val folder = "content://com.android.externalstorage.documents/tree/primary%3ADocuments"
    private val docs = DownloadCustomCategory(id, "Estudo", DownloadCustomCategoryIcon.DOCUMENT,
        listOf("pdf", "epub"), folder)

    @Test fun explicitAndAdvancedRulesPrecedeCustomAutomationAndRevocationFallsBack() {
        assertEquals("rule", suggestedCustomCategoryDestination(false, false, "rule", docs, setOf(folder)))
        assertNull(suggestedCustomCategoryDestination(true, false, "rule", docs, setOf(folder)))
        assertNull(suggestedCustomCategoryDestination(false, true, "rule", docs, setOf(folder)))
        assertEquals(folder, suggestedCustomCategoryDestination(false, false, null, docs, setOf(folder)))
        assertNull(suggestedCustomCategoryDestination(false, false, null, docs, setOf(folder + "%2Fother")))
    }

    @Test fun categoryOnlyMatchesFinalExtensionAndDoesNotReplaceBuiltInClassification() {
        assertEquals(docs, DownloadCustomCategoryPolicy.match(listOf(docs), "Arquivo.PDF"))
        assertNull(DownloadCustomCategoryPolicy.match(listOf(docs), "Arquivo.pdf.exe"))
        assertNull(DownloadCustomCategoryPolicy.match(listOf(docs), "pdf"))
        assertEquals(DownloadCategory.DOCUMENT, DownloadCategory.from("application/pdf", "Arquivo.pdf"))
    }

    @Test fun normalizationAndExactRegisteredTreeRejectMalformedOrAmbiguousSettings() {
        assertEquals(listOf("pdf", "epub"), DownloadCustomCategoryPolicy.parseExtensions(".PDF; EPUB, pdf"))
        assertNull(DownloadCustomCategoryPolicy.parseExtensions("*.pdf;archive.tar.gz"))
        assertEquals(null, DownloadCustomCategoryPolicy.validationError(listOf(docs)))
        assertTrue(DownloadCustomCategoryPolicy.validationError(listOf(docs, docs.copy(id = other, title = "Outros estudos"))) != null)
        assertTrue(DownloadCustomCategoryPolicy.validationError(listOf(docs.copy(title = "Vídeos"))) != null)
        assertFalse(DownloadCustomCategoryPolicy.safeTreeText("https://example.org/fake") )
        assertFalse(DownloadCustomCategoryPolicy.safeTreeText(folder + "?key=private"))
    }
}
