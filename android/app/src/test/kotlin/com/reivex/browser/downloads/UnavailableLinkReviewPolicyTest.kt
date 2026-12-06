package com.reivex.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnavailableLinkReviewPolicyTest {
    @Test fun confirmedHttpFailuresAreDistinctAnd403DoesNotAssertExpiration() {
        val rows = listOf(
            candidate("401", status = 401),
            candidate("403", status = 403),
            candidate("404", status = 404),
            candidate("410", status = 410).copy(lastFailurePhase = "TRANSFER"),
        )
        val result = workspaceReview(rows, "default", "default")
        assertEquals(listOf(
            UnavailableLinkReviewSummary("401", UnavailableLinkReason.AUTHENTICATION_REQUIRED),
            UnavailableLinkReviewSummary("403", UnavailableLinkReason.ACCESS_REFUSED),
            UnavailableLinkReviewSummary("404", UnavailableLinkReason.NOT_FOUND),
            UnavailableLinkReviewSummary("410", UnavailableLinkReason.GONE),
        ), result)
        assertEquals("O servidor recusou o acesso", result[1].reason.label)
        assertFalse(result[1].reason.label.contains("expir", ignoreCase = true))
    }

    @Test fun rejectsAnUnretainedStatusAndManualOrInProgressStates() {
        val confirmed = candidate("good")
        val rows = listOf("PAUSED", "QUEUED", "DOWNLOADING", "WAITING", "SAVING", "VERIFYING",
            "CORRUPT", "CANCELLED", "COMPLETE").map { state -> confirmed.copy(id = state, state = state) } + listOf(
            confirmed.copy(id = "unknown-phase", lastFailurePhase = null),
            confirmed.copy(id = "dest", lastFailurePhase = "DESTINATION"),
            confirmed.copy(id = "reset", attempts = 0),
            candidate("unknown", status = null),
            candidate("no-http", status = -1),
            candidate("ok", status = 200),
            candidate("rate", status = 429),
            candidate("outage", status = 503),
            confirmed,
        )
        assertEquals(listOf("good"), workspaceReview(rows, "default", null).map { it.id })
    }

    @Test fun currentVisibilityVerifiedWorkspaceAndSelectedQueueAreAllRequired() {
        val matching = candidate("matching", workspace = "work", queue = "articles")
        val rows = listOf(
            matching,
            matching.copy(id = "all-visible-queue", queueGroupId = "default"),
            matching.copy(id = "wrong-profile", verifiedWorkspaceId = "default"),
            matching.copy(id = "unknown-binding", verifiedWorkspaceId = null),
            matching.copy(id = "hidden", visible = false),
            matching.copy(id = "webdav", webDav = true),
            matching.copy(id = "cleanup", cleanupPending = true),
            matching.copy(id = "bad-queue", queueGroupId = ""),
        )
        assertEquals(listOf("matching"), workspaceReview(rows, "work", "articles").map { it.id })
        assertEquals(listOf("all-visible-queue", "matching"),
            workspaceReview(rows, "work", null).map { it.id })
        assertEquals(listOf("wrong-profile"), workspaceReview(rows, "default", "articles").map { it.id })
        assertTrue(workspaceReview(rows, "", null).isEmpty())
        assertTrue(workspaceReview(rows, "work", "").isEmpty())
    }

    @Test fun orderingUsesKnownCreationTimeThenStableIdNotFailureCategoryOrIterationOrder() {
        val rows = listOf(
            candidate("b", 410, createdAtMillis = 20),
            candidate("old", 403, createdAtMillis = 10),
            candidate("unknown", 401, createdAtMillis = 0),
            candidate("a", 404, createdAtMillis = 20),
        )
        val result = workspaceReview(rows, "default", "default")
        assertEquals(listOf("a", "b", "old", "unknown"), result.map { it.id })
        assertEquals(result, workspaceReview(rows.reversed(), "default", "default"))
    }

    @Test fun queueCenterMayReviewOnlyItsExactVisibleQueueAndErrorBucketWithoutUsingABrowserBinding() {
        val visible = candidate("visible", queue = "articles")
        val noBinding = visible.copy(id = "unknown-binding", verifiedWorkspaceId = null)
        val rows = listOf(visible, noBinding, visible.copy(id = "different-workspace", verifiedWorkspaceId = "work"),
            visible.copy(id = "other-queue", queueGroupId = "default"), visible.copy(id = "hidden", visible = false))
        fun queueReview(queueGroupId: String, bucket: TransferBucket?) = UnavailableLinkReviewPolicy.summaries(rows,
            UnavailableLinkReviewScope.AllVisibleQueue(queueGroupId, bucket)).map { it.id }
        assertEquals(listOf("different-workspace", "unknown-binding", "visible"), queueReview("articles", TransferBucket.ATTENTION))
        assertEquals(queueReview("articles", TransferBucket.ATTENTION), queueReview("articles", null))
        assertTrue(queueReview("articles", TransferBucket.PAUSED).isEmpty())
        assertTrue(queueReview("", TransferBucket.ATTENTION).isEmpty())
        assertEquals(listOf("visible"), workspaceReview(rows, "default", "articles").map { it.id })
    }

    private fun workspaceReview(rows: Iterable<UnavailableLinkReviewFacts>, workspaceId: String, queueGroupId: String?) =
        UnavailableLinkReviewPolicy.summaries(rows, UnavailableLinkReviewScope.VerifiedWorkspace(workspaceId, queueGroupId))

    private fun candidate(
        id: String,
        status: Int? = 403,
        createdAtMillis: Long = 0,
        workspace: String = "default",
        queue: String = "default",
    ) = UnavailableLinkReviewFacts(
        id = id, state = "ERROR", createdAtMillis = createdAtMillis, lastHttpStatus = status,
        lastFailurePhase = "CONNECTION", attempts = 1,
        verifiedWorkspaceId = workspace, queueGroupId = queue, visible = true, webDav = false, cleanupPending = false,
    )
}
