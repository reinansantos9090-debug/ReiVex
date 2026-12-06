package com.reivex.browser.downloads

internal sealed interface DownloadBatchQrResult {
    class Appended(val draft: String) : DownloadBatchQrResult
    data object Invalid : DownloadBatchQrResult
    data object Duplicate : DownloadBatchQrResult
    data object OverLimit : DownloadBatchQrResult
}

/** A QR code can supply one draft line. Never treats the payload as a command or contact. */
internal fun appendDownloadBatchQr(draft: String, payload: String?): DownloadBatchQrResult {
    val address = BrowserQrReaderPolicy.webAddress(payload)
        ?.takeIf { it.startsWith("https:", ignoreCase = true) } ?: return DownloadBatchQrResult.Invalid
    val separator = if (draft.isEmpty() || draft.endsWith('\n') || draft.endsWith('\r')) "" else "\n"
    if (draft.length > DOWNLOAD_BATCH_MAX_TEXT - separator.length - address.length) {
        return DownloadBatchQrResult.OverLimit
    }
    val updated = draft + separator + address
    val reviewed = reviewDownloadBatch(updated)
    if (reviewed.overLimit) return DownloadBatchQrResult.OverLimit
    val lastLine = updated.lineSequence().count()
    return when {
        reviewed.issues[lastLine] == DownloadBatchIssue.DUPLICATE -> DownloadBatchQrResult.Duplicate
        reviewed.links.lastOrNull()?.line == lastLine -> DownloadBatchQrResult.Appended(updated)
        else -> DownloadBatchQrResult.Invalid
    }
}
