package com.reivex.browser.downloads

import com.reivex.browser.downloads.MetalinkPieceResponsePolicy.Rejection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MetalinkPieceResponsePolicyTest {
    private fun rejection(vararg headers: Pair<String, String>, status: Int = 206) =
        MetalinkPieceResponsePolicy.rejection(status, 4L..7L, 12L, headers.asList())

    private val range = "Content-Range" to "bytes 4-7/12"

    @Test fun acceptsOnlyExactSingleRangeWithMatchingInclusiveLength() {
        assertNull(rejection(
            ("cONTENT-rANGE" to "\tByTeS 4-7/12 "),
            ("Content-Length" to " \t004\t"),
            ("Content-Encoding" to "IDENTITY"),
            ("Content-Type" to "application/octet-stream"),
        ))
        assertNull(MetalinkPieceResponsePolicy.rejection(206, 8L..8L, 9,
            listOf("Content-Range" to "bytes 8-8/9", "Content-Length" to "1")))
        assertNull(MetalinkPieceResponsePolicy.rejection(206, 0L..0L, 1,
            listOf("Content-Range" to "bytes 0-0/1", "Content-Length" to "1")))
    }

    @Test fun rejectsMismatchedRangeBoundsEvenWhenPayloadLengthWouldMatch() {
        listOf("bytes 3-6/12", "bytes 5-7/12", "bytes 4-8/12", "bytes 4-7/13").forEach { value ->
            assertEquals(value, Rejection.CONTENT_RANGE_MISMATCH, rejection("Content-Range" to value))
        }
    }

    @Test fun rejectsMissingUnsatisfiedAmbiguousAndMalformedRanges() {
        assertEquals(Rejection.CONTENT_RANGE_MISMATCH, rejection("Content-Length" to "4"))
        val invalid = listOf(
            "bytes */12", "bytes 4-7/*", "bytes 4-7/12, bytes 4-7/12",
            "bytes=4-7/12", "bytes +4-7/12", "bytes 4--7/12", "bytes 4-7/-12",
            "bytes 4-7/9223372036854775808", "byteſ 4-7/12", "bytes ４-7/12",
            "bytes\t4-7/12", "bytes  4-7/12", "bytes 4-7/12\r\n",
        )
        invalid.forEach { value ->
            assertEquals(value, Rejection.CONTENT_RANGE_MISMATCH, rejection("Content-Range" to value))
        }
    }

    @Test fun validatorCannotTurnAnotherStatusIntoAnAcceptedResponse() {
        listOf(200, 204, 304, 416).forEach { status ->
            assertEquals(Rejection.NOT_PARTIAL_CONTENT, rejection(range, "ETag" to "\"example\"", status = status))
        }
        assertEquals(Rejection.CONTENT_RANGE_MISMATCH, rejection("ETag" to "W/\"example\""))
        // The hash stage, not the presence or strength of an ETag, establishes piece identity.
        assertNull(rejection(range, "ETag" to "W/\"example\""))
    }

    @Test fun rejectsEveryRepeatedRelevantFieldEvenWhenValuesAreIdentical() {
        val duplicates = listOf(
            "Content-Range" to "bytes 4-7/12",
            "Content-Length" to "4",
            "Content-Encoding" to "identity",
            "Transfer-Encoding" to "chunked",
            "Content-Type" to "application/octet-stream",
            "Trailer" to "Digest",
        )
        for (field in duplicates) {
            val fields = if (field.first == "Content-Range") emptyList() else listOf(range)
            assertEquals(field.first, Rejection.AMBIGUOUS_HEADER, rejection(
                *(fields + field + (field.first.lowercase() to field.second)).toTypedArray(),
            ))
        }
        assertEquals(Rejection.INVALID_HEADER_NAME, rejection(range, "Content-Length " to "4"))
    }

    @Test fun rejectsAnyContentLengthOtherThanExactUnsignedDecimal() {
        listOf("0", "3", "5", "+4", "-4", "4,4", "4 4", "４", "", "9223372036854775808").forEach { value ->
            assertEquals(value, Rejection.CONTENT_LENGTH_MISMATCH, rejection(range, "Content-Length" to value))
        }
    }

    @Test fun acceptsMissingLengthOrPlainChunkedFramingForHashStage() {
        assertNull(rejection(range))
        assertNull(rejection(range, "Connection" to "close"))
        assertNull(rejection(range, "Transfer-Encoding" to "CHUNKED", "Trailer" to "Digest, X-Trace"))
        assertEquals(Rejection.CONFLICTING_FRAMING,
            rejection(range, "Transfer-Encoding" to "chunked", "Content-Length" to "4"))
        listOf("gzip, chunked", "chunked, chunked", "identity", "chunked;foo=bar", "chunKed", "").forEach { value ->
            assertEquals(value, Rejection.UNSUPPORTED_TRANSFER_ENCODING, rejection(range, "Transfer-Encoding" to value))
        }
        assertEquals(Rejection.UNSUPPORTED_TRAILER, rejection(range, "Transfer-Encoding" to "chunked",
            "Trailer" to "Digest, cONTENT-rANGE"))
    }

    @Test fun rejectsEncodedOrMultipleRepresentations() {
        listOf("gzip", "br", "identity, identity", "identity; q=1", "ıdentity", "").forEach { value ->
            assertEquals(value, Rejection.UNSUPPORTED_CONTENT_ENCODING, rejection(range, "Content-Encoding" to value))
        }
    }

    @Test fun validatesOneNonMultipartMediaType() {
        assertNull(rejection(range, "Content-Type" to "application/octet-stream ; name=\"a,b\"; charset=utf-8"))
        listOf("multipart/byteranges; boundary=abc", "MULTIPART/form-data", "application/*", "",
            "text/html,application/octet-stream", "octet-stream", "text/html; charset",
            "text/html; charset=utf-8; CHARSET=ascii", "text/html; name=\"unfinished", "text/html\r\n",
        ).forEach { value ->
            assertEquals(value, Rejection.UNSUPPORTED_CONTENT_TYPE, rejection(range, "Content-Type" to value))
        }
    }

    @Test fun safelyChecksNearLongMaxAndRejectsInvalidOrOversizedExpectations() {
        val last = Long.MAX_VALUE - 1
        assertNull(MetalinkPieceResponsePolicy.rejection(206, last..last, Long.MAX_VALUE,
            listOf("Content-Range" to "bytes $last-$last/${Long.MAX_VALUE}", "Content-Length" to "1")))
        listOf(-1L..1L to 12L, 7L..6L to 12L, 7L..7L to 7L, 0L..1L to 0L,
            0L..last to Long.MAX_VALUE, 0L..Long.MAX_VALUE to Long.MAX_VALUE,
        ).forEach { (requested, total) ->
            assertEquals(Rejection.INVALID_EXPECTATION,
                MetalinkPieceResponsePolicy.rejection(206, requested, total, emptyList()))
        }
        val limit = MetalinkPieceTable.MAX_PIECE_BYTES
        assertNull(MetalinkPieceResponsePolicy.rejection(206, 0L until limit, limit,
            listOf("Content-Range" to "bytes 0-${limit - 1}/$limit", "Content-Length" to "$limit")))
    }
}
