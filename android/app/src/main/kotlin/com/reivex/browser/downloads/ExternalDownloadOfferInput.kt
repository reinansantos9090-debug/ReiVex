package com.reivex.browser.downloads

import android.content.Intent

/** An external handoff never borrows the browser's active session. An exact URL is not prose. */
internal data class ExternalDownloadOfferInput(val isolated: Boolean, val exactUrl: String?) {
    companion object {
        fun read(action: String?, data: String?, sharedText: String?): ExternalDownloadOfferInput {
            fun exact(raw: String?): String? = raw?.trim()?.takeIf {
                it.length in 10..16384 && runCatching { DownloadHttp.validateUrl(it) }.isSuccess
            }
            val send = action == Intent.ACTION_SEND
            val view = action == Intent.ACTION_VIEW
            val uri = exact(data)
            val text = if (send) exact(sharedText) else null
            val chosen = when {
                view -> uri
                send && text != null && (uri == null || uri == text) -> text
                send && sharedText.isNullOrBlank() -> uri
                else -> null
            }
            return ExternalDownloadOfferInput(send || view, chosen)
        }
    }
}

/** Known direct, unsigned SEND shares keep the normal transfer path. */
internal fun protectFirstExternalDownloadGet(isView: Boolean, url: String): Boolean =
    isView || DownloadSignedLinkPolicy.avoidPrefetch(url) ||
        !(directReviewMayStartWithoutSize(url) ||
          DownloadSourceSelection.kind(url) == DownloadSourceSelection.Kind.DIRECT_FILE)

/** This title is a suggestion, not a verified filename or container. */
internal fun externalDownloadSuggestedName(title: String, url: String, suppliedName: String, referer: String): String {
    val fromResource = DownloadIdentity.suggestedName("", url, suppliedName, referer)
    if (!DownloadIdentity.isGenericMediaName(fromResource)) return fromResource
    val hint = title.trim().takeIf { it.length in 3..180 && it.count(Char::isLetter) >= 3 &&
        it.none { c -> c.isISOControl() || c in "/\\:*?\"<>|" } && !DownloadIdentity.isGenericMediaName(it) }
    return hint ?: fromResource
}
