package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32

class DownloadIntegritySfvTest {
    private fun parse(text: String) = DownloadIntegritySfv.parse(text.toByteArray(StandardCharsets.UTF_8))

    @Test fun parsesUtf8ManifestAndComments() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            "; lista\n# comentário\nsub/pacote-ação.zip  cbf43926\r\n".toByteArray(StandardCharsets.UTF_8)
        val result = DownloadIntegritySfv.parse(bytes)
        assertTrue(result.valid)
        assertEquals("sub/pacote-ação.zip", result.entries.single().path)
        assertEquals(0xCBF43926L, result.entries.single().crc32)
    }

    @Test fun rejectsMalformedUtf8AndInvalidCrcLine() {
        assertEquals(DownloadIntegritySfv.Error.INVALID_UTF8,
            DownloadIntegritySfv.parse(byteArrayOf(0xC3.toByte(), 0x28)).error)
        assertEquals(DownloadIntegritySfv.Error.INVALID_LINE, parse("file.zip 123").error)
    }

    @Test fun rejectsUnsafeAbsoluteAndEscapingPaths() {
        listOf("/sdcard/file", "../secret", "folder/../../secret", "C:\\secret", "\\server\\share", "https://host/file")
            .forEach { assertEquals(it, DownloadIntegritySfv.Error.UNSAFE_PATH, parse("$it 00000000").error) }
    }

    @Test fun rejectsDuplicateEntriesCaseInsensitively() {
        assertEquals(DownloadIntegritySfv.Error.DUPLICATE_PATH,
            parse("Archive.zip 00000000\narchive.ZIP 00000000").error)
    }

    @Test fun enforcesManifestSizeAndEntryLimits() {
        assertEquals(DownloadIntegritySfv.Error.MANIFEST_TOO_LARGE,
            DownloadIntegritySfv.parse(ByteArray(DownloadIntegritySfv.MAX_MANIFEST_BYTES + 1)).error)
        val tooMany = (0..DownloadIntegritySfv.MAX_ENTRIES).joinToString("\n") { "f$it 00000000" }
        assertEquals(DownloadIntegritySfv.Error.TOO_MANY_ENTRIES, parse(tooMany).error)
    }

    @Test fun comparesCrc32OfLocallyReadBytes() {
        val bytesReadFromLocalFile = "123456789".toByteArray(StandardCharsets.US_ASCII)
        val actual = CRC32().apply { update(bytesReadFromLocalFile) }.value
        val expected = parse("local.bin cbf43926").entries.single()
        assertEquals(DownloadIntegritySfv.Status.MATCH, DownloadIntegritySfv.compare(expected, actual))
        assertEquals(DownloadIntegritySfv.Status.MISMATCH,
            DownloadIntegritySfv.compare(expected, CRC32().value))
    }

    @Test fun relativePathsStayWithinConfirmedFolder() {
        assertTrue(DownloadIntegritySfv.safeRelativePath("folder/child.bin"))
        assertFalse(DownloadIntegritySfv.safeRelativePath("../child.bin"))
        assertFalse(DownloadIntegritySfv.safeRelativePath("folder/./child.bin"))
        assertFalse(DownloadIntegritySfv.safeRelativePath("folder//child.bin"))
    }
}