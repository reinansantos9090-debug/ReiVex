package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRecordExportTest {
    @Test fun excludesPathsAndUrlLikeLabelsFromTheReportedFilename() {
        assertEquals("report.pdf", DownloadRecordExport.safeFilename("/storage/private/report.pdf"))
        assertEquals("report.pdf", DownloadRecordExport.safeFilename("folder\\internal\\report.pdf"))
        assertEquals("Download", DownloadRecordExport.safeFilename("https://example.test/secret?key=value"))
    }

    @Test fun emptySelectionDoesNotAutomaticallyExportAnyRecord() {
        val preview = DownloadRecordExport.preview(listOf(record("selected-looking.bin")), emptySet(), includeLinks = true)
        assertTrue(preview.rows.isEmpty())
        assertFalse(preview.canExport)
        assertEquals("filename,status,bytes,url\r\n", DownloadRecordExport.csv(preview))
    }

    @Test fun includesLinkOnlyWhenUserEnablesItAndProvenanceIsVerifiedNormalAndUnauthenticated() {
        val candidate = record(
            url = "https://example.org/files/item.bin",
            authorization = DownloadExportAuthorization.VERIFIED_NO_AUTHORIZATION,
            sourceContext = DownloadExportSourceContext.VERIFIED_NORMAL,
        )
        val withoutToggle = DownloadRecordExport.preview(listOf(candidate), setOf(0))
        val withToggle = DownloadRecordExport.preview(listOf(candidate), setOf(0), includeLinks = true)

        assertNull(withoutToggle.rows.single().url)
        assertEquals(candidate.sourceUrl, withToggle.rows.single().url)
    }

    @Test fun formatsUrlLocallyWithoutResolvingOrFetchingIt() {
        val candidate = record(
            url = "https://not-resolved.invalid/path/file.bin",
            authorization = DownloadExportAuthorization.VERIFIED_NO_AUTHORIZATION,
            sourceContext = DownloadExportSourceContext.VERIFIED_NORMAL,
        )
        val preview = DownloadRecordExport.preview(listOf(candidate), setOf(0), includeLinks = true)
        assertEquals(candidate.sourceUrl, preview.rows.single().url)
        assertTrue(DownloadRecordExport.csv(preview).contains("not-resolved.invalid"))
    }

    @Test fun unknownAuthAndPrivateOrUnknownSourceContextProduceMetadataOnlyRows() {
        val candidates = listOf(
            record(url = "https://example.org/a"),
            record(url = "https://example.org/b", authorization = DownloadExportAuthorization.AUTHENTICATION_PRESENT,
                sourceContext = DownloadExportSourceContext.VERIFIED_NORMAL),
            record(url = "https://example.org/c", authorization = DownloadExportAuthorization.VERIFIED_NO_AUTHORIZATION,
                sourceContext = DownloadExportSourceContext.PRIVATE),
            record(url = "https://example.org/d", authorization = DownloadExportAuthorization.VERIFIED_NO_AUTHORIZATION),
        )
        val preview = DownloadRecordExport.preview(candidates, candidates.indices.toSet(), includeLinks = true)
        assertEquals(4, preview.rows.size)
        assertTrue(preview.rows.all { it.url == null })
        assertEquals("example.bin", preview.rows.first().filename)
    }

    @Test fun rejectsUnsafeOrSignedUrlsEvenWithVerifiedProvenance() {
        val unsafeUrls = listOf(
            "http://example.org/file",
            "https://user:pass@example.org/file",
            "https://example.org/file?token=secret",
            "https://example.org/file#part",
            "https://example.org/signed/file",
            "https://example.org/auth/session",
        )
        val candidates = unsafeUrls.map { url ->
            record(url = url, authorization = DownloadExportAuthorization.VERIFIED_NO_AUTHORIZATION,
                sourceContext = DownloadExportSourceContext.VERIFIED_NORMAL)
        }
        val preview = DownloadRecordExport.preview(candidates, candidates.indices.toSet(), includeLinks = true)
        assertTrue(preview.rows.all { it.url == null })
        assertEquals(candidates.size, preview.rows.size) // metadata remains available
    }

    @Test fun quotesCommaQuotesAndCrLfAndNeutralizesFormulaPrefixes() {
        val preview = DownloadRecordExport.preview(
            listOf(record(name = "=1, \"x\"\r\ncontinued", knownBytes = 9)), setOf(0),
        )
        assertEquals(
            "filename,status,bytes,url\r\n\"'=1, \"\"x\"\"\r\ncontinued\",Concluído,9,\r\n",
            DownloadRecordExport.csv(preview),
        )

        val bomPrefix = DownloadRecordExport.preview(
            listOf(record(name = "\uFEFF=SUM(1,2)")), setOf(0),
        )
        assertTrue(DownloadRecordExport.csv(bomPrefix).contains("\"'\uFEFF=SUM(1,2)\""))
    }

    @Test fun capsRowsAndUtf8CsvBytes() {
        val simpleRows = List(DownloadRecordExport.MAX_ROWS + 10) { record(name = "file-$it") }
        val rowPreview = DownloadRecordExport.preview(simpleRows, simpleRows.indices.toSet())
        assertEquals(DownloadRecordExport.MAX_ROWS, rowPreview.rows.size)
        assertEquals(10, rowPreview.omittedCount)

        val longUrl = "https://example.org/" + "a".repeat(8_000)
        val longRows = List(200) {
            record(url = longUrl, authorization = DownloadExportAuthorization.VERIFIED_NO_AUTHORIZATION,
                sourceContext = DownloadExportSourceContext.VERIFIED_NORMAL)
        }
        val bytePreview = DownloadRecordExport.preview(longRows, longRows.indices.toSet(), includeLinks = true)
        assertTrue(bytePreview.rows.size < longRows.size)
        assertTrue(bytePreview.csvBytes <= DownloadRecordExport.MAX_CSV_BYTES)
        assertEquals(bytePreview.csvBytes, DownloadRecordExport.csvUtf8(bytePreview).size)
    }

    @Test fun missingOrNegativeByteCountsStayBlankAndStatusIsMappedToFriendlyText() {
        val preview = DownloadRecordExport.preview(
            listOf(record(knownBytes = -10), record(knownBytes = null, status = DownloadRecordExportStatus.UNKNOWN)),
            setOf(0, 1),
        )
        assertNull(preview.rows[0].knownBytes)
        assertNull(preview.rows[1].knownBytes)
        assertEquals("Desconhecido", preview.rows[1].status)
    }

    private fun record(
        name: String = "example.bin",
        status: DownloadRecordExportStatus = DownloadRecordExportStatus.COMPLETE,
        knownBytes: Long? = 123,
        url: String? = null,
        authorization: DownloadExportAuthorization = DownloadExportAuthorization.UNKNOWN,
        sourceContext: DownloadExportSourceContext = DownloadExportSourceContext.UNKNOWN,
    ) = DownloadRecordExportCandidate(name, status, knownBytes, url, authorization, sourceContext)
}
