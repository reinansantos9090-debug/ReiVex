package com.reivex.browser.downloads

/** Range seeking is enabled only on the same validator and representation guarded by download resume. */
internal object ProgressiveRangePolicy {
    /** Playback may prioritize ranges only inside the already negotiated split plan. */
    fun shouldPrioritize(sessionAvailable: Boolean, rangeSafe: Boolean, connections: Int,
        existingSplitPlan: Boolean, disabled: Boolean): Boolean =
        sessionAvailable && rangeSafe && connections > 1 && existingSplitPlan && !disabled

    fun canPrioritize(
        status: Int,
        acceptRanges: String?,
        initialRange: DownloadHttp.Range?,
        total: Long,
        contentLength: Long,
        validator: String?,
        contentEncoding: String?,
        disabledForItem: Boolean,
    ): Boolean = !disabledForItem && total > 0L &&
        RangeFallbackCheckpoint.strong(validator) &&
        contentEncoding?.let { it.equals("identity", ignoreCase = true) } != false &&
        serverConfirmsParallelRanges(status, acceptRanges, initialRange, total, contentLength)
}
