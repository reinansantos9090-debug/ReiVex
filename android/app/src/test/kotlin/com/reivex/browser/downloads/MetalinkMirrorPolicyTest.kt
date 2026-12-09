package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MetalinkMirrorPolicyTest {
    private fun next(
        sourceCount: Int = 3,
        currentIndex: Int = 0,
        fallbackAttempts: Int = 0,
        status: Int? = 404,
        connectFailure: Boolean = false,
        bodyStarted: Boolean = false,
    ) = MetalinkMirrorPolicy.nextSourceIndex(
        sourceCount, currentIndex, fallbackAttempts, status, connectFailure, bodyStarted,
    )

    @Test fun originUnavailableAndServerFailuresMayUseTheNextConfirmedSource() {
        assertEquals(1, next(status = 404))
        assertEquals(1, next(status = 410))
        assertEquals(1, next(status = 503))
        assertEquals(1, next(status = null, connectFailure = true))
    }

    @Test fun authenticationRateLimitAndOtherClientErrorsDoNotSwitchMirrors() {
        assertNull(next(status = 401))
        assertNull(next(status = 403))
        assertNull(next(status = 429))
        assertNull(next(status = 400))
        assertNull(next(status = null))
    }

    @Test fun fallbackNeverCombinesBytesAndHasABoundedAttemptCount() {
        assertNull(next(bodyStarted = true))
        assertNull(next(fallbackAttempts = MetalinkMirrorPolicy.MAX_ALTERNATES))
        assertNull(next(sourceCount = 1))
        assertNull(next(sourceCount = MetalinkMirrorPolicy.MAX_SOURCES + 1))
        assertEquals(2, next(currentIndex = 1, fallbackAttempts = 1))
        assertNull(next(currentIndex = 2))
    }
    @Test fun aBodyInterruptionNeedsPieceHashesAndKeepsStatusRestrictions() {
        fun fallback(hasPieceHashes: Boolean, status: Int? = null, interrupted: Boolean = true) =
            MetalinkMirrorPolicy.nextSourceIndex(2, 0, 0, status,
                connectionFailureBeforeHeaders = false, bodyStarted = true,
                hasPieceHashes = hasPieceHashes, interruptedBody = interrupted)
        assertEquals(1, fallback(hasPieceHashes = true))
        assertNull(fallback(hasPieceHashes = false))
        assertNull(fallback(hasPieceHashes = true, interrupted = false))
        for (status in listOf(401, 403, 429)) assertNull(fallback(hasPieceHashes = true, status))
    }

}
