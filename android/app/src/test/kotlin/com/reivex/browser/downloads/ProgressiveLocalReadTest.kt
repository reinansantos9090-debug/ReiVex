package com.reivex.browser.downloads

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ProgressiveLocalReadTest {
    @Test fun onlyConfirmedNonSeekableDescriptorGetsFolderDiagnostic() {
        val nonSeekable = ProgressiveReaderNotSeekableException(IOException("fixture"))
        val issue = assertThrows(ProgressiveReadUnsupportedException::class.java) {
            progressiveLocalRead { throw nonSeekable }
        }
        assertEquals(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE, issue.reason)
        assertSame(nonSeekable, issue.cause)

        for (failure in listOf(IOException("short read"), SecurityException("private fixture"))) {
            val transient = assertThrows(ProgressiveReadUnavailableException::class.java) {
                progressiveLocalRead { throw failure }
            }
            assertEquals(ProgressiveUnavailableReason.READ_UNAVAILABLE, transient.reason)
            assertSame(failure, transient.cause)
        }
        assertEquals(2, progressiveLocalRead { requireProgressiveBytes(2, 4) })
    }

    @Test fun storageWrapperRetainsOnlyAnExplicitNonSeekabilityProof() {
        val proof = ProgressiveReaderNotSeekableException(IOException("synthetic ESPIPE proof"))
        val unsupported = assertThrows(ProgressiveReadUnsupportedException::class.java) {
            progressiveLocalRead { withDownloadStorageAccess { throw proof } }
        }
        assertEquals(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE, unsupported.reason)
        assertSame(proof, unsupported.cause?.cause)

        val unavailable = assertThrows(ProgressiveReadUnavailableException::class.java) {
            progressiveLocalRead { withDownloadStorageAccess { throw IOException("Illegal seek text only") } }
        }
        assertEquals(ProgressiveUnavailableReason.READ_UNAVAILABLE, unavailable.reason)
        assertThrows(ProgressiveReadInterruptedException::class.java) {
            progressiveLocalRead { withDownloadStorageAccess { throw java.nio.channels.ClosedByInterruptException() } }
        }
    }

    @Test fun providerEofIsNotMediaEofAndItDoesNotPoisonTheNextRead() {
        for (count in listOf(-1, 0, 5)) {
            val failure = assertThrows(ProgressiveReadUnavailableException::class.java) {
                progressiveLocalRead { requireProgressiveBytes(count, 4) }
            }
            assertEquals(ProgressiveUnavailableReason.READ_UNAVAILABLE, failure.reason)
        }
        assertEquals(4, progressiveLocalRead { requireProgressiveBytes(4, 4) })
    }

    @Test fun closingReaderNeverReportsAFolderProblem() {
        var closed = false
        assertThrows(ProgressiveReadInterruptedException::class.java) {
            progressiveLocalRead(isClosed = { closed }) {
                closed = true
                throw IOException("closed by the player")
            }
        }
        assertThrows(ProgressiveReadInterruptedException::class.java) {
            progressiveLocalRead(isClosed = { closed }) { error("must not read after close") }
        }
    }
}
