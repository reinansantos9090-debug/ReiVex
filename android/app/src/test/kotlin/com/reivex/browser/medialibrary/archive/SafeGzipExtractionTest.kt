package com.reivex.browser.medialibrary.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.concurrent.CancellationException
import java.util.zip.GZIPOutputStream

class SafeGzipExtractionTest {
    @Test fun validGzipStreamsPayloadAndUsesOuterFilenameOnly() {
        val payload = "plain document\n".toByteArray()
        val output = ByteArrayOutputStream()
        val compressed = gzip(payload)
        val bytes = GzipDocumentExtractor.extract(
            ByteArrayInputStream(compressed), output, startedAtNanos = 1L, nowNanos = { 2L },
        )
        assertEquals(payload.size.toLong(), bytes)
        assertEquals(payload.toList(), output.toByteArray().toList())
        assertEquals("report.tar", GzipDocumentExtractor.outputName("report.tar.gz"))
        assertEquals("document", GzipDocumentExtractor.outputName("document.GZ"))
    }

    @Test fun invalidCrcIsRejectedBeforeCallerCanCommitStagedOutput() {
        val corrupt = gzip("content".toByteArray()).also { it[it.size - 8] = (it[it.size - 8].toInt() xor 1).toByte() }
        assertThrows(java.util.zip.ZipException::class.java) {
            GzipDocumentExtractor.extract(
                ByteArrayInputStream(corrupt), ByteArrayOutputStream(), startedAtNanos = 1L, nowNanos = { 2L },
            )
        }
    }

    @Test fun compressedAndExpandedByteLimitsAreEnforced() {
        val packed = gzip(ByteArray(128) { it.toByte() })
        assertThrows(GzipExtractionLimit::class.java) {
            GzipDocumentExtractor.extract(
                ByteArrayInputStream(packed), ByteArrayOutputStream(), maxCompressedBytes = 8,
                startedAtNanos = 1L, nowNanos = { 2L },
            )
        }
        val emptyGzip = gzip(byteArrayOf())
        val trailingData = emptyGzip + ByteArray(64) { 1 }
        assertThrows(GzipExtractionLimit::class.java) {
            GzipDocumentExtractor.extract(
                ByteArrayInputStream(trailingData), ByteArrayOutputStream(),
                maxCompressedBytes = emptyGzip.size.toLong() + 4,
                startedAtNanos = 1L, nowNanos = { 2L },
            )
        }
        assertThrows(GzipExtractionLimit::class.java) {
            GzipDocumentExtractor.extract(
                ByteArrayInputStream(packed), ByteArrayOutputStream(), maxOutputBytes = 127,
                startedAtNanos = 1L, nowNanos = { 2L },
            )
        }
    }

    @Test fun copyBufferStaysBoundedForLargeOutput() {
        val payload = ByteArray(8 * 1024 * 1024) { (it % 251).toByte() }
        val sink = CountingSink()
        val size = GzipDocumentExtractor.extract(
            ByteArrayInputStream(gzip(payload)), sink, maxOutputBytes = payload.size.toLong(),
            startedAtNanos = 1L, nowNanos = { 2L },
        )
        assertEquals(payload.size.toLong(), size)
        assertEquals(payload.size.toLong(), sink.written)
        assertEquals(64 * 1024, GzipDocumentExtractor.BUFFER_BYTES)
    }

    @Test fun cancellationAndDeadlineAbortDuringStreaming() {
        assertThrows(CancellationException::class.java) {
            GzipDocumentExtractor.extract(
                ByteArrayInputStream(gzip(ByteArray(4096))), ByteArrayOutputStream(),
                startedAtNanos = 1L, nowNanos = { 2L }, checkActive = { throw CancellationException("cancelled") },
            )
        }
        assertThrows(GzipExtractionTimeout::class.java) {
            GzipDocumentExtractor.extract(
                ByteArrayInputStream(gzip(ByteArray(4096))), ByteArrayOutputStream(),
                startedAtNanos = 1L, nowNanos = { 1L + GzipDocumentExtractor.MAX_DURATION_NANOS + 1 },
            )
        }
    }

    @Test fun outputNameMustBeOneSafeLeafDerivedFromTheSelectedGzipName() {
        listOf(".gz", "..gz", "../report.gz", "folder/report.gz", "folder\\report.gz", "report.zip").forEach { name ->
            assertThrows(IllegalArgumentException::class.java) { GzipDocumentExtractor.outputName(name) }
        }
    }

    private fun gzip(payload: ByteArray): ByteArray = ByteArrayOutputStream().also { bytes ->
        GZIPOutputStream(bytes).use { it.write(payload) }
    }.toByteArray()

    private class CountingSink : OutputStream() {
        var written = 0L
        override fun write(value: Int) { written++ }
        override fun write(buffer: ByteArray, offset: Int, length: Int) { written += length }
    }
}
