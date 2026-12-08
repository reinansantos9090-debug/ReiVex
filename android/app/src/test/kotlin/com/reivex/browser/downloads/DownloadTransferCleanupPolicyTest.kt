package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadTransferCleanupPolicyTest {
    @Test fun deleteCountConfirmsRemoval() {
        assertEquals(TransferUriCleanupResult.DELETED, classifyTransferUriCleanup(1, true))
    }

    @Test fun zeroDeleteWithConfirmedMissingDocumentIsResolved() {
        assertEquals(TransferUriCleanupResult.MISSING, classifyTransferUriCleanup(0, false))
    }

    @Test fun zeroDeleteWithExistingOrUnqueryableDocumentRetainsReference() {
        assertEquals(TransferUriCleanupResult.FAILED, classifyTransferUriCleanup(0, true))
        assertEquals(TransferUriCleanupResult.FAILED, classifyTransferUriCleanup(0, null))
    }

    @Test fun safCleanupUsesDocumentsContractDeletion() {
        var documentDeletes = 0
        var resolverDeletes = 0
        val result = deleteTransferUri(
            usesSafTree = true,
            deleteDocument = { documentDeletes++; true },
            deleteContent = { resolverDeletes++; 0 },
        )
        assertEquals(1, result)
        assertEquals(1, documentDeletes)
        assertEquals(0, resolverDeletes)
    }

    @Test fun mediaStoreCleanupKeepsResolverDeletionPath() {
        var documentDeletes = 0
        var resolverDeletes = 0
        val result = deleteTransferUri(
            usesSafTree = false,
            deleteDocument = { documentDeletes++; true },
            deleteContent = { resolverDeletes++; 2 },
        )
        assertEquals(2, result)
        assertEquals(0, documentDeletes)
        assertEquals(1, resolverDeletes)
    }

    @Test fun unsupportedSafDeletionRemainsUnresolvedForRetry() {
        val result = deleteTransferUri(
            usesSafTree = true,
            deleteDocument = { false },
            deleteContent = { error("SAF must not use ContentResolver.delete") },
        )
        assertEquals(0, result)
        assertEquals(TransferUriCleanupResult.FAILED, classifyTransferUriCleanup(result, true))
    }

    @Test fun cancelledTransferMayNotAttachLateUriInSameGeneration() {
        assertFalse(mayAttachTransferUri("CANCELLED", 4L, 4L, true))
        assertFalse(mayAttachTransferUri("DOWNLOADING", 5L, 4L, false))
        assertTrue(mayAttachTransferUri("DOWNLOADING", 4L, 4L, false))
    }

    @Test fun pendingCancelledCleanupIsRetriedOnlyWhenNoWorkerRemains() {
        assertTrue(shouldRetryCancelledTransferCleanup("CANCELLED", true, false))
        assertFalse(shouldRetryCancelledTransferCleanup("CANCELLED", true, true))
        assertFalse(shouldRetryCancelledTransferCleanup("DOWNLOADING", true, false))
        assertFalse(shouldRetryCancelledTransferCleanup("CANCELLED", false, false))
    }

    @Test fun cancellingBeforeUriExistsStillSchedulesCleanupWithoutTouchingCompletedFiles() {
        val starting = JSONObject().put("state", "DOWNLOADING")
        assertTrue(markDownloadCancelled(starting))
        assertEquals("CANCELLED", starting.getString("state"))
        assertTrue(starting.getBoolean("transferCleanupPending"))
        val complete = JSONObject().put("state", "COMPLETE")
        assertFalse(markDownloadCancelled(complete))
        assertEquals("COMPLETE", complete.getString("state"))
        assertFalse(complete.has("transferCleanupPending"))
    }

    @Test fun staleDigestCannotOverwriteTheUsersControlDecision() {
        fun row(state: String, generation: Long = 4, signature: String = "signature") =
            JSONObject().put("state", state).put("generation", generation).put("signature", signature)

        for (item in listOf(row("PAUSED"), row("CANCELLED"), row("VERIFYING", 5), row("VERIFYING", signature = "replacement"))) {
            val before = item.toString()
            assertFalse(markDownloadHashMismatch(item, 4, "signature"))
            assertEquals(before, item.toString())
        }
        val active = row("VERIFYING")
        assertTrue(markDownloadHashMismatch(active, 4, "signature"))
        assertEquals("CORRUPT", active.getString("state"))
    }
}
