package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class DownloadBatchQrTest {
    @Test fun appendsOneEditableHttpsLineWithoutChangingEarlierLines() {
        val draft = "http://example.test/one.zip\nNota manual"
        val address = "https://example.test/two.zip?token=kept%20verbatim#fragment"
        val result = appendDownloadBatchQr(draft, address) as DownloadBatchQrResult.Appended
        assertEquals("$draft\n$address", result.draft)
        assertEquals(listOf(1, 3), reviewDownloadBatch(result.draft).links.map { it.line })
        assertEquals(address, reviewDownloadBatch(result.draft).links.last().url)
        for (ending in listOf("", "\n", "\r", "\r\n")) {
            val base = "https://example.test/original$ending"
            val updated = appendDownloadBatchQr(base, address) as DownloadBatchQrResult.Appended
            assertEquals(2, reviewDownloadBatch(updated.draft).links.last().line)
        }
    }

    @Test fun rejectsNonHttpsCommandsListsAndCredentials() {
        for (payload in listOf(null, "", "http://example.test/a", "intent://example.test", "https://a.test\nhttps://b.test",
            "https://example.test/a https://example.test/b", "https://user:password@example.test/a",
            "https://example.test/#\u202e", "https://example.test:99999/a", "https://example.test/" + "a".repeat(2100))) {
            assertSame(DownloadBatchQrResult.Invalid, appendDownloadBatchQr("", payload))
        }
    }

    @Test fun followsExistingDuplicateAndLimitRulesWithoutDroppingDraft() {
        assertSame(DownloadBatchQrResult.Duplicate,
            appendDownloadBatchQr("https://example.test/a#one\r", "https://example.test/a#two"))
        val full = (1..DOWNLOAD_BATCH_MAX_LINKS).joinToString("\n") { "https://example.test/$it" }
        assertSame(DownloadBatchQrResult.OverLimit, appendDownloadBatchQr(full, "https://example.test/next"))
        assertSame(DownloadBatchQrResult.OverLimit,
            appendDownloadBatchQr(" ".repeat(DOWNLOAD_BATCH_MAX_TEXT), "https://example.test/next"))
    }
}
