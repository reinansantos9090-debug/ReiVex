package com.reivex.browser.downloads

import java.io.InputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadIntegrityPolicyTest {
    @Test fun hashesKnownTestVectors() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            calculateDownloadSha256(byteArrayOf().inputStream()),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            calculateDownloadSha256("abc".byteInputStream()),
        )
    }

    @Test fun streamsAcrossMultipleBuffersAndHandlesZeroRead() {
        var remaining = 1_000_000
        var first = true
        val stream = object : InputStream() {
            override fun read(): Int {
                if (remaining == 0) return -1
                remaining--
                return 'a'.code
            }

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (first) {
                    first = false
                    return 0
                }
                if (remaining == 0) return -1
                val count = minOf(remaining, length, 4093)
                bytes.fill('a'.code.toByte(), offset, offset + count)
                remaining -= count
                return count
            }
        }
        assertEquals(
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
            calculateDownloadSha256(stream),
        )
        assertEquals(0, remaining)
    }

    @Test fun checksCancellationBetweenChunksAndAtEof() {
        var checks = 0
        assertThrows(CancellationException::class.java) {
            calculateDownloadSha256(ByteArray(150_000).inputStream()) {
                if (++checks == 2) throw CancellationException("cancelled")
            }
        }
        checks = 0
        assertThrows(CancellationException::class.java) {
            calculateDownloadSha256(byteArrayOf().inputStream()) {
                if (++checks == 2) throw CancellationException("cancelled")
            }
        }
    }

    @Test fun validatesExpectedDigestAndComparesWithoutReadingAgain() {
        val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(sha, normalizeExpectedSha256("  ${sha.uppercase()}\n"))
        assertNull(normalizeExpectedSha256(sha.dropLast(1)))
        assertNull(normalizeExpectedSha256(sha.dropLast(1) + "Ｇ"))
        assertNull(normalizeExpectedSha256("sha256:" + sha))
        assertEquals(DownloadIntegrityMatch.NO_EXPECTED_HASH, compareDownloadSha256(sha, " "))
        assertEquals(DownloadIntegrityMatch.INVALID_EXPECTED_HASH, compareDownloadSha256(sha, "ca"))
        assertEquals(DownloadIntegrityMatch.MATCH, compareDownloadSha256(sha, sha.uppercase()))
        assertEquals(DownloadIntegrityMatch.MISMATCH, compareDownloadSha256(sha, "a".repeat(64)))
    }

    @Test fun providerNameIsPureDisplayAndDoesNotIncludePathOrFormattingControls() {
        assertEquals("arquivo.zip", safeDownloadIntegrityName("/storage/arquivo\u202E.zip\n"))
        assertEquals("arquivo.zip", safeDownloadIntegrityName("C:\\pasta\\arquivo.zip"))
        assertNull(safeDownloadIntegrityName(".."))
        assertEquals(120, safeDownloadIntegrityName("x".repeat(241))?.length)
    }
}
