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
}
