package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadNamingRulesTest {
    private val prefix = DownloadRenameRule.Operation.Prefix("Leitura - ")
    private val suffix = DownloadRenameRule.Operation.SuffixBeforeExtension(" - salvo")
    private val hostRule = requireNotNull(DownloadNamingRules.validated("example.test", "pdf", prefix))
    private val extensionRule = requireNotNull(DownloadNamingRules.validated(null, ".PDF", suffix))

    @Test fun usesFirstMatchingRuleAndRequiresAllItsCriteria() {
        val rules = listOf(hostRule, extensionRule)
        assertEquals("Leitura - texto.PDF", suggest(rules, "https://EXAMPLE.test/pasta", "texto.PDF"))
        assertEquals("texto - salvo.pdf", suggest(rules, "https://sub.example.test/a.pdf", "texto.pdf"))
        assertNull(suggest(rules, "https://example.test/a.epub", "texto.epub"))
        assertEquals("texto - salvo.pdf", suggest(rules.reversed(), "https://example.test/a.pdf", "texto.pdf"))
    }

    @Test fun doesNotFallThroughTheFirstMatchOrRewriteTheExtension() {
        val replace = requireNotNull(DownloadNamingRules.validated("example.test", "pdf",
            DownloadRenameRule.Operation.ReplaceLiteral("rascunho", "revisado")))
        assertNull(suggest(listOf(replace, extensionRule), "http://example.test/a", "texto.pdf"))
        assertEquals("texto.revisado.PDF", suggest(listOf(replace), "http://example.test/a", "texto.rascunho.PDF"))
        val archive = requireNotNull(DownloadNamingRules.validated("example.test", "gz", suffix))
        assertEquals("arquivo - salvo.tar.gz", suggest(listOf(archive), "http://example.test/a", "arquivo.tar.gz"))
    }

    @Test fun rejectsUnsupportedTargetsAndUnsafeRuleFields() {
        assertNull(suggest(listOf(extensionRule), "file:///texto.pdf", "texto.pdf"))
        assertNull(suggest(listOf(extensionRule), "https://user@example.test/a.pdf", "texto.pdf"))
        assertNull(suggest(listOf(extensionRule), "https://example.test/live.m3u8", "texto.pdf"))
        assertNull(suggest(listOf(extensionRule), "https://example.test/live%2Empd", "texto.pdf"))
        assertNull(suggest(listOf(extensionRule), "https://example.test/a.pdf", "../texto.pdf"))
        assertNull(DownloadNamingRules.validated("*.example.test", null, prefix))
        assertNull(DownloadNamingRules.validated("https://example.test/a", null, prefix))
        assertNull(DownloadNamingRules.validated(null, null, prefix))
        assertNull(DownloadNamingRules.validated(null, "tar.gz", prefix))
        assertNull(DownloadNamingRules.validated(null, "pdf", DownloadRenameRule.Operation.Prefix("../")))
        assertNull(DownloadNamingRules.validated(null, "pdf", DownloadRenameRule.Operation.Prefix("\u202e")))
    }

    @Test fun preservesUserDecisionThroughLateMetadataAndProtectsExistingDownloads() {
        val rules = listOf(extensionRule)
        val url = "https://example.test/a.pdf"
        val preview = DownloadNamingRules.suggest(rules, url, "base.pdf", true, false)
        assertNotNull(preview)
        assertNull(DownloadRenameRule.confirmedFilename(requireNotNull(preview), false, true))
        assertNull(DownloadNamingRules.suggest(rules, url, "manualmente.pdf", true, true))
        assertNull(DownloadNamingRules.suggest(rules, url, "metadados.pdf", true, true))
        assertNull(DownloadNamingRules.suggest(rules, url, "base - salvo.pdf", true, true))
        assertNull(DownloadNamingRules.suggest(rules, url, "base.pdf", false, false))
    }

    @Test fun boundsRuleCountAndResultSize() {
        assertNull(suggest(List(DownloadNamingRules.LIMIT + 1) { extensionRule },
            "https://example.test/a.pdf", "texto.pdf"))
        assertNull(suggest(listOf(extensionRule), "https://example.test/a.pdf", "a".repeat(196) + ".pdf"))
    }

    private fun suggest(rules: List<DownloadNamingRules.Rule>, url: String, name: String): String? =
        DownloadNamingRules.suggest(rules, url, name, newFileReview = true, userChoseName = false)?.proposedFilename
}
