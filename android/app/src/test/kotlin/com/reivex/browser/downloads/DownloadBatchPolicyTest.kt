package com.reivex.browser.downloads

import java.io.IOException
import java.nio.charset.CharacterCodingException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadBatchPolicyTest {
    @Test fun reviewKeepsInputOrderAndOriginalLineNumbers() {
        val result = reviewDownloadBatch(
            "\uFEFF https://sample.example/one.zip?x=1 \r\n\r\nhttp://sample.example/two.tar\n" +
                "https://sample.example/one.zip?x=1\nfile:///somewhere\nhttps://u:p@sample.example/three.txt",
        )
        assertEquals(listOf(1, 3), result.links.map { it.line })
        assertEquals("https://sample.example/one.zip?x=1", result.links.first().url)
        assertEquals("sample.example", result.links.first().host)
        assertEquals(DownloadBatchIssue.DUPLICATE, result.issues[4])
        assertEquals(DownloadBatchIssue.INVALID_LINK, result.issues[5])
        assertEquals(DownloadBatchIssue.INVALID_LINK, result.issues[6])
        assertFalse(result.links.first().toString().contains("sample.example"))
    }

    @Test fun differentQueriesAreNotSilentlyDeduplicated() {
        val result = reviewDownloadBatch("https://sample.example/file?version=1\nhttps://sample.example/file?version=2")
        assertEquals(2, result.links.size)
        assertTrue(result.issues.isEmpty())
    }

    @Test fun rejectsOversizedInputWithoutReturningAPartialBatch() {
        val result = reviewDownloadBatch((1..DOWNLOAD_BATCH_MAX_LINKS + 1)
            .joinToString("\n") { "https://sample.example/$it" })
        assertTrue(result.overLimit)
        assertTrue(result.links.isEmpty())
        assertTrue(reviewDownloadBatch("a".repeat(DOWNLOAD_BATCH_MAX_TEXT + 1)).overLimit)
        assertEquals(DownloadBatchIssue.URL_TOO_LONG,
            reviewDownloadBatch("https://sample.example/" + "a".repeat(16_385)).issues.values.single())
    }

    @Test fun readsUtf8WithBomAndChecksSizeAndEncoding() {
        val text = "https://sample.example/arquivo"
        assertEquals(text, readDownloadBatchText(("\uFEFF" + text).byteInputStream()))
        assertEquals(DOWNLOAD_BATCH_MAX_TEXT,
            readDownloadBatchText(ByteArray(DOWNLOAD_BATCH_MAX_TEXT) { 65 }.inputStream()).length)
        assertThrows(IllegalArgumentException::class.java) {
            readDownloadBatchText(ByteArray(DOWNLOAD_BATCH_MAX_TEXT + 1) { 65 }.inputStream())
        }
        assertThrows(CharacterCodingException::class.java) {
            readDownloadBatchText(byteArrayOf(0xC3.toByte(), 0x28).inputStream())
        }
    }

    @Test fun largeFileIsReviewedWithoutExtendingNumberedAndPasteLimits() {
        val text = (1..180).joinToString("\n") { "https://sample.example/$it?tag=" + "a".repeat(600) }
        assertTrue(reviewDownloadBatch(text).overLimit)
        val file = reviewDownloadBatchFile(text.byteInputStream(), csv = false)
        assertEquals(180, file.links.size)
        assertEquals(180, file.links.last().line)
        assertTrue(file.issues.isEmpty())
    }

    @Test fun csvFindsLinkHeaderAndPreservesSignedQueriesAndLineNumbers() {
        val text = """
            nome,Endereço
            "um, dois","https://sample.example/file?signature=a,b#one"
            "um ""apelido"" extra",https://sample.example/file?signature=a,bad
            outro,"https://sample.example/file?signature=a,b#two"
            sem endereço,
        """.trimIndent()
        val file = reviewDownloadBatchFile(text.byteInputStream(), csv = true)
        assertEquals(listOf(2, 3), file.links.map { it.line })
        assertEquals("https://sample.example/file?signature=a,b#one", file.links.first().url)
        assertEquals(DownloadBatchIssue.DUPLICATE, file.issues[4])
        assertEquals(DownloadBatchIssue.INVALID_LINK, file.issues[5])
    }

    @Test fun headerlessCsvKeepsFirstLinkAndCountsAllDataRowsAtTheLimit() {
        val max = DOWNLOAD_BATCH_IMPORT_MAX_LINKS
        val firstUrl = "https://sample.example/file?version=1"
        val text = buildString {
            appendLine("$firstUrl,link")
            appendLine("https://sample.example/file?version=2,")
            for (line in 3..(max - 2)) appendLine("https://sample.example/$line,")
            appendLine("$firstUrl#duplicate,")
            appendLine("invalid,")
        }
        val file = reviewDownloadBatchFile(text.byteInputStream(), csv = true)
        assertFalse(file.overLimit)
        assertEquals(max - 2, file.links.size)
        assertEquals(listOf(1, 2), file.links.take(2).map { it.line })
        assertEquals(firstUrl, file.links.first().url)
        assertEquals(
            mapOf(max - 1 to DownloadBatchIssue.DUPLICATE, max to DownloadBatchIssue.INVALID_LINK),
            file.issues,
        )

        val overflow = reviewDownloadBatchFile((text + firstUrl).byteInputStream(), csv = true)
        assertTrue(overflow.overLimit)
        assertTrue(overflow.links.isEmpty())
        assertTrue(overflow.issues.isEmpty())
    }

    @Test fun refusesFileBeyondRowOrByteBoundAndAmbiguousCsvContinuations() {
        val max = DOWNLOAD_BATCH_IMPORT_MAX_LINKS
        val text = (1..max + 1).joinToString("\n") { "https://sample.example/$it" }
        val file = reviewDownloadBatchFile(text.byteInputStream(), csv = false)
        assertTrue(file.overLimit)
        assertTrue(file.links.isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            reviewDownloadBatchFile(ByteArray(DOWNLOAD_BATCH_IMPORT_MAX_BYTES + 1) { 65 }.inputStream(), csv = false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            reviewDownloadBatchFile("\"fila\nhttps://sample.example/indesejado\n\"".byteInputStream(), csv = true)
        }
    }

    @Test fun schedulesOnceForAPartiallyAcceptedBatch() = runBlocking {
        val links = reviewDownloadBatch((1..3).joinToString("\n") { "https://sample.example/$it" }).links
        val calls = mutableListOf<Int>()
        var schedules = 0
        val report = submitDownloadBatch(links, enqueue = {
            calls += it.line
            if (it.line == 2) throw IOException()
        }, schedule = { schedules++ })
        assertEquals(listOf(1, 2, 3), calls)
        assertEquals(2, report.accepted)
        assertEquals(listOf(2), report.failedLines)
        assertEquals(1, schedules)
        assertFalse(report.schedulingFailure)
    }

    @Test fun allFailuresDoNotScheduleAndScheduleFailureDoesNotDiscardEnqueues() = runBlocking {
        val links = reviewDownloadBatch("https://sample.example/a").links
        val rejected = submitDownloadBatch(links, enqueue = { throw IOException() }, schedule = { error("Unexpected") })
        assertEquals(0, rejected.accepted)
        assertEquals(listOf(1), rejected.failedLines)
        assertFalse(rejected.schedulingFailure)

        val accepted = submitDownloadBatch(links, enqueue = {}, schedule = { throw IOException() })
        assertEquals(1, accepted.accepted)
        assertTrue(accepted.failedLines.isEmpty())
        assertTrue(accepted.schedulingFailure)
    }
}
