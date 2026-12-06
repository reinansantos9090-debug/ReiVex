package com.reivex.browser.downloads

import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class GeneratedDataDownloadPolicyTest {
    private fun decode(uri: String, name: String? = null) =
        GeneratedDataDownloadPolicy.decode(uri, name, explicitSave = true)

    private fun rejects(uri: String) {
        assertThrows(IllegalArgumentException::class.java) { decode(uri) }
    }

    @Test fun explicitActionIsAlwaysRequiredIncludingPlainTextAndPdf() {
        listOf("image/png", "text/plain", "application/pdf").forEach { mime ->
            assertThrows(IllegalArgumentException::class.java) {
                GeneratedDataDownloadPolicy.decode("data:$mime;base64,YQ==", null, explicitSave = false)
            }
        }
    }

    @Test fun decodesCanonicalBase64WithEveryPaddingLength() {
        listOf("a", "ab", "abc", "abcd").forEach { value ->
            val file = decode("data:video/mp4;base64,${Base64.getEncoder().encodeToString(value.toByteArray())}", "clip.mp4")
            assertArrayEquals(value.toByteArray(), file.bytes)
            assertEquals("video/mp4", file.mimeType)
            assertEquals("clip.mp4", file.fileName)
        }
    }

    @Test fun acceptsCaseInsensitiveSchemeMimeAndEncodingWithoutGuessing() {
        val result = decode("DATA:IMAGE/JPEG;BASE64,YQ==", "Photo.JPEG")
        assertEquals("image/jpeg", result.mimeType)
        assertEquals("Photo.jpeg", result.fileName)
    }

    @Test fun percentModePreservesPlusAndDecodesUtf8Once() {
        val result = decode("data:text/plain;charset=utf-8,A+B%20caf%C3%A9%0A%2520")
        assertEquals("A+B café\n%20", result.bytes.toString(Charsets.UTF_8))
        assertEquals("download.txt", result.fileName)
    }

    @Test fun supportsPercentEncodedBinaryWithoutCorruptingBytes() {
        assertArrayEquals(byteArrayOf(0, -1, 127, 32), decode("data:audio/flac,%00%FF%7f%20").bytes)
    }

    @Test fun doesNotSniffOrInventAFormatFromPayload() {
        assertEquals("image/png", decode("data:image/png,not-a-valid-png").mimeType)
        rejects("data:application/octet-stream,%89PNG")
    }

    @Test fun rejectsActiveExecutableAndUnlistedFormats() {
        listOf("image/svg+xml", "text/html", "text/javascript", "application/javascript",
            "application/xml", "text/xml", "application/vnd.android.package-archive",
            "application/zip", "image/x-icon", "application/octet-stream").forEach {
            rejects("data:$it;base64,YQ==")
        }
    }

    @Test fun requiresAnExplicitMimeAndValidHeader() {
        listOf("data:,hello", "data:;base64,YQ==", "data:text/plain", "https://example.test/file",
            "data: text/plain,abc", "data:text/plain ,abc", "data:text/plain,", "data:text/plain;,abc").forEach(::rejects)
    }

    @Test fun rejectsUnrecognizedDuplicateOrMisorderedParameters() {
        listOf("text/plain;name=file.txt", "text/plain;charset=latin-1", "image/png;charset=utf-8",
            "text/plain;charset=utf-8;charset=utf-8", "text/plain;base64;charset=utf-8",
            "text/plain;base64;base64", "image/png; base64").forEach { rejects("data:$it,YQ==") }
    }

    @Test fun rejectsUnpaddedIncorrectlyPaddedAndNonCanonicalBase64() {
        listOf("YQ", "YQ=", "YQ===", "====", "Y=Q=", "=WJj", "YW=J", "YR==", "YWJ=",
            "YWJj=", "YQ==AAAA", "YWJj-___", "%59Q==", " YQ==", "YQ==\n", "Y\tQ==").forEach {
            rejects("data:image/png;base64,$it")
        }
    }

    @Test fun rejectsMalformedPercentEncodingAndRawWhitespaceOrUnicode() {
        listOf("%", "%0", "%XY", "%1G", "a b", "a\nb", "a\tb", "café", "a#fragment", "a\\b", "<tag>", "\u007f").forEach {
            rejects("data:text/plain,$it")
        }
    }

    @Test fun rejectsMalformedUtf8AndControlBytesInPlainText() {
        listOf("%FF", "%C0%AF", "%ED%A0%80", "%E2%82", "%00", "%01", "%7F").forEach {
            rejects("data:text/plain,$it")
        }
    }

    @Test fun validatesDeclaredAsciiButAcceptsUtf8PlainText() {
        assertEquals("A\tB\r\n", decode("data:text/plain;charset=us-ascii,A%09B%0D%0A").bytes.toString(Charsets.US_ASCII))
        rejects("data:text/plain;charset=us-ascii,caf%C3%A9")
        assertEquals("café", decode("data:text/plain,caf%C3%A9").bytes.toString(Charsets.UTF_8))
    }

    @Test fun acceptsKnownMediaTypesAndPdfOnlyAsExplicitDocuments() {
        listOf("image/avif", "audio/aac", "audio/opus", "audio/webm", "video/x-matroska",
            "video/quicktime", "video/x-msvideo", "application/pdf").forEach {
            assertEquals(it, decode("data:$it;base64,YQ==").mimeType)
        }
    }

    @Test fun sanitizesPathsControlCharactersAndMisleadingSuffixes() {
        val result = decode("data:image/png;base64,YQ==", "../secret\\evil\n\u202E.apk")
        assertEquals("_secret_evil__.png", result.fileName)
        assertFalse(result.fileName.contains('/'))
        assertFalse(result.fileName.contains('\\'))
        assertEquals("exploit.txt", decode("data:text/plain,hello", "exploit.html").fileName)
        assertEquals("download.pdf", decode("data:application/pdf,hello", "...").fileName)
    }

    @Test fun boundsFileNamesWithoutLosingAMatchingExtension() {
        val result = decode("data:image/jpeg,YQ", "a".repeat(10_000) + ".jpeg")
        assertTrue(result.fileName.length <= 160)
        assertTrue(result.fileName.endsWith(".jpg"))
        assertEquals("Photo.jpeg", decode("data:image/jpeg,YQ", "Photo.JPEG").fileName)
    }

    @Test fun rejectsOverlongHeaderAndOverallInput() {
        rejects("data:text/plain;" + "a".repeat(129) + ",hello")
        rejects("data:image/png," + "A".repeat(GeneratedDataDownloadPolicy.MAX_URI_CHARS))
    }

    @Test fun enforcesBase64DecodedBoundBeforeAllocation() {
        val max = GeneratedDataDownloadPolicy.MAX_DECODED_BYTES
        val accepted = "A".repeat((max / 3) * 4) + "AA=="
        assertEquals(max, decode("data:image/png;base64,$accepted").bytes.size)
        rejects("data:image/png;base64," + "A".repeat(((max + 2) / 3) * 4))
    }

    @Test fun enforcesPercentDecodedBoundForEncodedAndRawBytes() {
        val max = GeneratedDataDownloadPolicy.MAX_DECODED_BYTES
        assertEquals(max, decode("data:image/png," + "%00".repeat(max)).bytes.size)
        rejects("data:image/png," + "a".repeat(max + 1))
    }

    @Test fun errorsDoNotRevealThePrivatePayload() {
        val secret = "private-document-content"
        val failure = assertThrows(IllegalArgumentException::class.java) {
            decode("data:text/html,$secret")
        }
        assertFalse(failure.message.orEmpty().contains(secret))
    }
}
