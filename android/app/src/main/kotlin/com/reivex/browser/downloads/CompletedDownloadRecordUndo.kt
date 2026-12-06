package com.reivex.browser.downloads

/** Opaque, short-lived handle to an existing completed row that was soft-hidden. */
internal data class CompletedDownloadRecordUndo(
    val id: String,
    val token: String,
    val scopeProfileId: String,
    val recordProfileId: String,
    val generation: Long,
    val output: String,
    val signature: String,
    val secretFingerprint: String,
    val expiresAtMillis: Long,
)

internal object CompletedDownloadRecordUndoPolicy {
    const val WINDOW_MILLIS = 30_000L
    const val HIDDEN_KEY = "completedRecordUndoHidden"
    const val TOKEN_KEY = "completedRecordUndoToken"
    const val EXPIRES_KEY = "completedRecordUndoExpiresAt"
    const val SCOPE_KEY = "completedRecordUndoScope"

    fun canRestore(
        state: String,
        hidden: Boolean,
        tokenMatches: Boolean,
        generationMatches: Boolean,
        outputMatches: Boolean,
        signatureMatches: Boolean,
        recordProfileMatches: Boolean,
        scopeProfileId: String,
        currentScopeProfileId: String,
        expiresAtMillis: Long,
        nowMillis: Long,
        duplicateRecordExists: Boolean,
    ): Boolean = state == "COMPLETE" && hidden && tokenMatches && generationMatches &&
        outputMatches && signatureMatches && recordProfileMatches &&
        scopeProfileId.isNotBlank() && scopeProfileId == currentScopeProfileId &&
        expiresAtMillis > nowMillis && !duplicateRecordExists
}
