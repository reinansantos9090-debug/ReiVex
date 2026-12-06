package com.reivex.browser.downloads

import android.system.ErrnoException
import android.system.OsConstants
import java.io.IOException
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.ClosedChannelException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProgressiveReadFailuresTest {
    @Test fun temporaryEofReopensAndNeverBecomesMediaEof() {
        var attempts = 0
        var discards = 0
        var retryWaits = 0
        val read = retryStaleProgressiveReader({ false }, { discards++ }, { retryWaits++ }) {
            progressiveReaderCount(if (++attempts == 1) -1 else 16)
        }
        assertEquals(16, read)
        assertEquals(2, attempts)
        assertEquals(1, discards)
        assertEquals(1, retryWaits)
    }

    @Test fun staleReadIsBoundedAndReportsWaitingNotUnsupported() {
        var attempts = 0
        val failure = assertThrows(ProgressiveReadUnavailableException::class.java) {
            retryStaleProgressiveReader({ false }, {}, {}) { attempts++; progressiveReaderCount(0) }
        }
        assertEquals(3, attempts)
        assertEquals(ProgressiveUnavailableReason.READ_TIMEOUT, failure.reason)
    }

    @Test fun wrappedInterruptDoesNotBecomeAProviderFailure() {
        val failure = IOException("wrapped", ClosedByInterruptException())
        assertTrue(progressiveReadFailure(failure) is ProgressiveReadInterruptedException)
        assertTrue(progressiveReadFailure(IOException("closed", ClosedChannelException()), cancelled = true)
            is ProgressiveReadInterruptedException)
        assertTrue(progressiveReadFailure(IOException("old descriptor", ClosedChannelException()))
            is ProgressiveReaderStaleException)
    }

    @Test fun actualNonseekableAndPermissionFailuresRemainDistinctAndAreNotRetried() {
        val unseekable = IOException("wrapped", ErrnoException("pread", OsConstants.ESPIPE))
        val classified = progressiveReadFailure(unseekable) as ProgressiveReadUnsupportedException
        assertEquals(ProgressiveUnavailableReason.PROVIDER_NOT_SEEKABLE, classified.reason)
        assertSame(unseekable, classified.cause)
        val denied = IOException("wrapped", SecurityException())
        assertSame(denied, progressiveReadFailure(denied))
        var attempts = 0
        assertSame(denied, assertThrows(IOException::class.java) {
            retryStaleProgressiveReader({ false }, {}, {}) { attempts++; throw progressiveReadFailure(denied) }
        })
        assertEquals(1, attempts)
    }
}
