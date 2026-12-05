package com.reivex.browser.offline

import com.reivex.browser.downloads.BrowserReaderBlock
import com.reivex.browser.downloads.BrowserReaderDocument
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.rules.TemporaryFolder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class OfflineSearchTextTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun extractsVisibleHtmlFromOlderPlainMhtml() {
        val file = archive(
            "MIME-Version: 1.0\r\nContent-Type: multipart/related; boundary=\"old-boundary\"\r\n\r\n" +
                "--old-boundary\r\nContent-Type: text/html; charset=UTF-8\r\n\r\n" +
                "<html><head><title>private head</title></head><body><h1>Olá &amp; mundo</h1>" +
                "<script>secretToken()</script><style>.hidden{}</style><p>Texto visível</p></body></html>\r\n" +
                "--old-boundary--\r\n"
        )
        val text = OfflineSearchText.extract(file)
        assertTrue(text.contains("Olá & mundo"))
        assertTrue(text.contains("Texto visível"))
        assertFalse(text.contains("private head"))
        assertFalse(text.contains("secretToken"))
        assertFalse(text.contains(".hidden"))
    }

    @Test fun supportsBase64HtmlAndChoosesFirstHtmlPartOnly() {
        val encoded = java.util.Base64.getMimeEncoder().encodeToString("<p>First document</p>".toByteArray())
        val file = archive(
            "MIME-Version: 1.0\nContent-Type: multipart/related; boundary=b\n\n" +
                "--b\nContent-Type: text/html; charset=UTF-8\nContent-Transfer-Encoding: base64\n\n$encoded\n" +
                "--b\nContent-Type: text/html\n\n<p>Secondary document</p>\n--b--\n"
        )
        val text = OfflineSearchText.extract(file)
        assertTrue(text.contains("First document"))
        assertFalse(text.contains("Secondary document"))
    }

    @Test fun rejectsMalformedOrOversizedArchivesWithoutThrowing() {
        assertEquals("", OfflineSearchText.extract(archive("not a MIME archive")))
        val tooLarge = temp.newFile("too-large.mhtml")
        tooLarge.writeBytes(ByteArray((OfflineSearchText.MAX_ARCHIVE_BYTES + 1).toInt()))
        assertEquals("", OfflineSearchText.extract(tooLarge))
    }

    @Test fun matchesWithoutCaseAccentOrCompatibilityDifferences() {
        assertTrue(OfflineSearchText.matches("Crème   ＣＡＦÉ", "CREME cafe"))
        assertFalse(OfflineSearchText.matches("Crème café", "tea"))
    }

    @Test fun exportsANativeReaderDocumentToSearchableInertArchive() {
        val source = BrowserReaderDocument("Guia & notícia", listOf(
            BrowserReaderBlock("Tópico de segurança", true),
            BrowserReaderBlock("Também preserva texto com <palavras> e acentos.", false),
        ))
        val serialized = offlineArticleArchive(source)
        val text = OfflineSearchText.extract(archive(serialized))
        assertTrue(text.contains("Guia & notícia"))
        assertTrue(text.contains("Tópico de segurança"))
        assertTrue(text.contains("<palavras>"))
        assertFalse(serialized.contains("cookie", ignoreCase = true))
    }

    private fun archive(content: String): File = temp.newFile("page.mhtml").apply { writeText(content) }
}
