package com.reivex.browser.downloads

internal enum class DownloadCardAction { OPEN, PAUSE, RESUME, RESTART, RENEW_LINK }

internal sealed interface DownloadCardProgress {
    data class Fraction(val value: Float) : DownloadCardProgress
    data object Indeterminate : DownloadCardProgress
    data object Hidden : DownloadCardProgress
}

/** Maps existing queue state to presentation; does not send commands or start downloads. */
internal fun downloadCardAction(state: String, httpStatus: Int = -1): DownloadCardAction? = when {
    state == "COMPLETE" -> DownloadCardAction.OPEN
    state in DownloadState.pending && state != "SAVING" -> DownloadCardAction.PAUSE
    // 403 can be a transient CDN/session refusal of a still-valid link, so
    // the primary action retries it; "Atualizar link" stays in the card
    // menu for ERROR items. 401/404/410 still ask for a fresh link first.
    state == "ERROR" && httpStatus in setOf(401,404,410) -> DownloadCardAction.RENEW_LINK
    state == "PAUSED" || state == "ERROR" -> DownloadCardAction.RESUME
    state == "CORRUPT" -> DownloadCardAction.RESTART
    else -> null
}

internal fun downloadCardProgress(state: String, percent: Int?): DownloadCardProgress = when {
    (state == "DOWNLOADING" || state == "PAUSED") && percent != null && percent in 0..99 ->
        DownloadCardProgress.Fraction(percent / 100f)
    state == "DOWNLOADING" || state == "VERIFYING" || state == "SAVING" -> DownloadCardProgress.Indeterminate
    else -> DownloadCardProgress.Hidden
}
