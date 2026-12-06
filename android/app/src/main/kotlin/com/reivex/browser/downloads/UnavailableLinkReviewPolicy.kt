package com.reivex.browser.downloads

internal enum class UnavailableLinkReason(val httpStatus: Int, val label: String) {
    AUTHENTICATION_REQUIRED(401, "O servidor solicitou autenticação"),
    ACCESS_REFUSED(403, "O servidor recusou o acesso"),
    NOT_FOUND(404, "Arquivo não encontrado no servidor"),
    GONE(410, "Arquivo não está mais disponível neste endereço"),
}

/**
 * Non-secret facts from the current `DownloadStore` row: `id`, `state`, `created`,
 * `lastHttpStatus`, `lastFailurePhase`, `attempts`, the resolved queue group
 * (`DownloadItem.queueGroupId`) and visibility/WebDAV/cleanup flags. The caller provides
 * `verifiedWorkspaceId` only after verifying scope with the existing session-binding contract;
 * the public row alone cannot prove the item's profile. Unknown bindings must stay null.
 */
internal data class UnavailableLinkReviewFacts(
    val id: String,
    val state: String,
    val createdAtMillis: Long,
    val lastHttpStatus: Int?,
    val lastFailurePhase: String?,
    val attempts: Int,
    val verifiedWorkspaceId: String?,
    val queueGroupId: String,
    val visible: Boolean,
    val webDav: Boolean,
    val cleanupPending: Boolean,
)

internal sealed interface UnavailableLinkReviewScope {
    /** Browser surface: no unknown binding may be treated as belonging to the default profile. */
    data class VerifiedWorkspace(val workspaceId: String, val selectedQueueId: String?) : UnavailableLinkReviewScope

    /** Local Transfer Center only: reuses one already visible queue/bucket, never grants session access. */
    data class AllVisibleQueue(val queueGroupId: String, val selectedBucket: TransferBucket?) : UnavailableLinkReviewScope
}

/** Pair the ID with a currently visible row for display; this contains no URL, headers or free-form error text. */
internal data class UnavailableLinkReviewSummary(val id: String, val reason: UnavailableLinkReason)

/** Read-only selection for an explicitly opened review. Never resolves, probes or refreshes a link. */
internal object UnavailableLinkReviewPolicy {
    /** Newest task creation first (not failure time), then by ID to keep ties stable. */
    fun summaries(
        rows: Iterable<UnavailableLinkReviewFacts>,
        scope: UnavailableLinkReviewScope,
    ): List<UnavailableLinkReviewSummary> = rows.asSequence()
        .filter { it.visible && !it.webDav && !it.cleanupPending && it.id.isNotBlank() &&
            it.queueGroupId.isNotBlank() && inScope(it, scope) }
        .mapNotNull { row -> reason(row)?.let { reason -> row to reason } }
        .sortedWith(compareByDescending<Pair<UnavailableLinkReviewFacts, UnavailableLinkReason>> {
            it.first.createdAtMillis.coerceAtLeast(0L)
        }.thenBy { it.first.id })
        .map { (row, reason) -> UnavailableLinkReviewSummary(row.id, reason) }
        .toList()

    private fun inScope(row: UnavailableLinkReviewFacts, scope: UnavailableLinkReviewScope): Boolean = when (scope) {
        is UnavailableLinkReviewScope.VerifiedWorkspace -> scope.workspaceId.isNotBlank() &&
            row.verifiedWorkspaceId == scope.workspaceId &&
            (scope.selectedQueueId == null || row.queueGroupId == scope.selectedQueueId)
        is UnavailableLinkReviewScope.AllVisibleQueue -> row.queueGroupId == scope.queueGroupId &&
            (scope.selectedBucket == null || scope.selectedBucket == TransferBucket.ATTENTION)
    }

    private fun reason(row: UnavailableLinkReviewFacts): UnavailableLinkReason? {
        // DownloadEngine also saves interim response status, but its terminal failure transaction
        // writes ERROR, attempts, phase and the confirmed status together. Unclassified errors use -1.
        // Do not depend on lastFailureKind: it is a JVM class simple name and may change under R8.
        // Manual PAUSED can retain old status and has no trusted paused-for-link marker.
        if (row.state != "ERROR" || row.attempts <= 0 ||
            (row.lastFailurePhase != "CONNECTION" && row.lastFailurePhase != "TRANSFER")) return null
        return UnavailableLinkReason.entries.firstOrNull { it.httpStatus == row.lastHttpStatus }
    }
}
