package com.reivex.browser.downloads

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompletedDownloadRecordUndoPolicyTest {
    private fun restoreAllowed(
        state: String = "COMPLETE",
        hidden: Boolean = true,
        tokenMatches: Boolean = true,
        generationMatches: Boolean = true,
        outputMatches: Boolean = true,
        signatureMatches: Boolean = true,
        recordProfileMatches: Boolean = true,
        scope: String = "profile-a",
        currentScope: String = "profile-a",
        expiry: Long = 50_000,
        now: Long = 10_000,
        duplicate: Boolean = false,
    ) = CompletedDownloadRecordUndoPolicy.canRestore(
        state, hidden, tokenMatches, generationMatches, outputMatches, signatureMatches,
        recordProfileMatches, scope, currentScope, expiry, now, duplicate,
    )

    @Test fun restoresOnlyTheSameCompletedTombstoneInTheSameScopeBeforeExpiry() {
        assertTrue(restoreAllowed())
        assertFalse(restoreAllowed(state = "DOWNLOADING"))
        assertFalse(restoreAllowed(hidden = false))
        assertFalse(restoreAllowed(tokenMatches = false))
        assertFalse(restoreAllowed(generationMatches = false))
        assertFalse(restoreAllowed(outputMatches = false))
        assertFalse(restoreAllowed(signatureMatches = false))
        assertFalse(restoreAllowed(recordProfileMatches = false))
        assertFalse(restoreAllowed(currentScope = "profile-b"))
        assertFalse(restoreAllowed(expiry = 10_000))
    }

    @Test fun neverRestoresWhenAnotherVisibleRecordWouldDuplicateIt() {
        assertFalse(restoreAllowed(duplicate = true))
    }
}
