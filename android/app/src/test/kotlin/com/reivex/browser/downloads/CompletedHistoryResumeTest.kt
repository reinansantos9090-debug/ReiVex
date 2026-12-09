package com.reivex.browser.downloads

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class CompletedHistoryResumeTest {
    private val activeUndo = CompletedDownloadRecordUndo(
        "id", "token", "work", "work", 1L, "output", "signature", "fingerprint", 1L,
    )

    @Test
    fun historyReadFailureSurfacesWarningWithoutPublishingAnUndo() = runBlocking {
        var lookedUpProfile: String? = null
        var undo: CompletedDownloadRecordUndo? = null
        var warning: String? = null
        loadCompletedHistoryOnResume(
            readScope = { "work" },
            readCurrentUndo = { undo },
            readLatestUndo = { profile ->
                lookedUpProfile = profile
                throw IllegalStateException("database unavailable")
            },
            showUndo = { undo = it },
            reportFailure = { warning = it },
        )

        assertEquals("work", lookedUpProfile)
        assertEquals("Não foi possível verificar o histórico removido. Os arquivos foram preservados.", warning)
        assertNull(undo)
    }

    @Test
    fun profileReadFailurePreservesDisplayedUndoAndReportsWarning() = runBlocking {
        var undo: CompletedDownloadRecordUndo? = activeUndo
        var warning: String? = null
        loadCompletedHistoryOnResume(
            readScope = { throw ClassCastException("malformed profile preference") },
            readCurrentUndo = { undo },
            readLatestUndo = { error("History must not be read without a profile") },
            showUndo = { undo = it },
            reportFailure = { warning = it },
        )

        assertSame(activeUndo, undo)
        assertEquals("Não foi possível verificar o histórico removido. Os arquivos foram preservados.", warning)
    }

    @Test
    fun cancellationPropagatesWithoutWarning() = runBlocking {
        val cancellation = CancellationException("screen disposed")
        try {
            loadCompletedHistoryOnResume(
                readScope = { "work" },
                readCurrentUndo = { null },
                readLatestUndo = { throw cancellation },
                showUndo = { fail("Cancelled history read must not change state") },
                reportFailure = { fail("Cancellation must not surface as a warning") },
            )
            fail("Expected cancellation to propagate")
        } catch (error: CancellationException) {
            assertSame(cancellation, error)
        }
    }

    @Test
    fun historyReadDoesNotOverwriteUndoAddedWhileLoading() = runBlocking {
        var undo: CompletedDownloadRecordUndo? = null
        loadCompletedHistoryOnResume(
            readScope = { "work" },
            readCurrentUndo = { undo },
            readLatestUndo = {
                undo = activeUndo
                activeUndo.copy(token = "earlier")
            },
            showUndo = { undo = it },
            reportFailure = { fail("Unexpected warning: $it") },
        )

        assertSame(activeUndo, undo)
    }
}
