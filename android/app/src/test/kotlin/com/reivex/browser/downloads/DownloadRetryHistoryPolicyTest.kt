package com.reivex.browser.downloads

import com.reivex.browser.downloads.DownloadFailureMessage.Phase
import com.reivex.browser.downloads.DownloadRetryHistoryPolicy.Entry
import com.reivex.browser.downloads.DownloadRetryHistoryPolicy.Event
import com.reivex.browser.downloads.DownloadRetryHistoryPolicy.Failure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRetryHistoryPolicyTest {
    private fun event(at: Long = 1000L) =
        Event(at, Phase.CONNECTION, Failure.HTTP_STATUS, 503, at + 500L, 0L)

    @Test fun structuralFieldsRoundTripAndUnknownMeasurementsStayUnknown() {
        val first = event()
        val second = Event(1800L, Phase.FINISHING, Failure.STORAGE)
        val encoded = DownloadRetryHistoryPolicy.append(
            DownloadRetryHistoryPolicy.append(null, 3L, first), 3L, second,
        )
        assertEquals(listOf(Entry(1L, first), Entry(2L, second)), DownloadRetryHistoryPolicy.read(encoded, 3L))
        assertEquals("v1:3\n1,1000,CONNECTION,http,503,1500,0\n2,1800,FINISHING,storage,-,-,-", encoded)
    }

    @Test fun boundsRetentionAndPayloadWithLongestRepresentableValues() {
        var encoded: String? = "v1:${Long.MAX_VALUE}\n" +
            "${Long.MAX_VALUE - 32},${Long.MAX_VALUE},DESTINATION,integrity,599,${Long.MAX_VALUE},${Long.MAX_VALUE}"
        repeat(2 * DownloadRetryHistoryPolicy.MAX_ENTRIES) {
            val event = Event(Long.MAX_VALUE, Phase.DESTINATION, Failure.INTEGRITY,
                599, Long.MAX_VALUE, Long.MAX_VALUE)
            encoded = DownloadRetryHistoryPolicy.append(encoded, Long.MAX_VALUE, event)
            assertTrue(requireNotNull(encoded).length <= DownloadRetryHistoryPolicy.MAX_ENCODED_LENGTH)
        }
        val entries = DownloadRetryHistoryPolicy.read(encoded, Long.MAX_VALUE)
        assertEquals(DownloadRetryHistoryPolicy.MAX_ENTRIES, entries.size)
        assertEquals(Long.MAX_VALUE - 15, entries.first().sequence)
        assertEquals(Long.MAX_VALUE, entries.last().sequence)
        assertEquals(Long.MAX_VALUE, entries.last().event.measuredBodyBytes)
    }

    @Test fun retentionUsesItsOwnSequenceAndToleratesWallClockRollback() {
        val one = event()
        val two = event(at = 900L)
        val first = DownloadRetryHistoryPolicy.append(null, 0L, one)
        val second = DownloadRetryHistoryPolicy.append(first, 0L, two)
        // Identical structural data can legitimately describe two different attempts.
        val third = DownloadRetryHistoryPolicy.append(second, 0L, two)
        assertEquals(listOf(Entry(1L, one), Entry(2L, two), Entry(3L, two)),
            DownloadRetryHistoryPolicy.read(third, 0L))
    }

    @Test fun newGenerationNeverPreservesOldAttemptData() {
        val current = DownloadRetryHistoryPolicy.append(null, 2L, event())
        assertTrue(DownloadRetryHistoryPolicy.read(current, 3L).isEmpty())
        val next = DownloadRetryHistoryPolicy.append(current, 3L, event())
        assertEquals(listOf(Entry(1L, event())), DownloadRetryHistoryPolicy.read(next, 3L))
        assertTrue(DownloadRetryHistoryPolicy.read(next, 2L).isEmpty())
        assertTrue(DownloadRetryHistoryPolicy.read("v2:3\n1,1000,CONNECTION,http,503,1500,0", 3L).isEmpty())
    }

    @Test fun tolerantReviewSkipsMalformedRowsWithoutConvertingInvalidFieldsToUnknown() {
        val encoded = """
            v1:3
            1,1000,CONNECTION,http,503,1500,0
            2,1000,CONNECTION,http,-,1500,0
            2,1000,CONNECTION,tls,499,999,0
            2,1000,INVALID,tls,-,-,-
            2,1000,CONNECTION,https://example.org/?token=secret,503,1500,0
            2,1000,CONNECTION,dns,-,-,not-bytes
            2,1000,CONNECTION,tls,999,-,-
            2,1000,CONNECTION,tls,-,-,9223372036854775808
            02,1000,CONNECTION,tls,-,-,-
            2,1000,CONNECTION,dns,-,-,-,surprise
            3,1000,TRANSFER,timeout,-,-,-
            1,1000,TRANSFER,timeout,-,-,-
        """.trimIndent()
        assertEquals(
            listOf(Entry(1L, event()), Entry(3L, Event(1000L, Phase.TRANSFER, Failure.TIMEOUT))),
            DownloadRetryHistoryPolicy.read(encoded, 3L),
        )
    }

    @Test fun invalidNewEventsAndOversizedStoredArraysAreRejected() {
        for (invalid in listOf(
            event().copy(occurredAtMs = 0L),
            event().copy(httpStatus = 999), event().copy(httpStatus = null),
            event().copy(retryAtMs = 999L), event().copy(measuredBodyBytes = -1L),
        )) {
            assertNull(DownloadRetryHistoryPolicy.append(null, 0L, invalid))
        }
        assertNull(DownloadRetryHistoryPolicy.append(null, -1L, event()))
        assertTrue(DownloadRetryHistoryPolicy.read("v1:0\n" + "x".repeat(2048), 0L).isEmpty())
        assertTrue(DownloadRetryHistoryPolicy.read(
            "v1:0\n" + "1,1000,CONNECTION,http,503,1500,0\n".repeat(16), 0L,
        ).isEmpty())
    }
}
