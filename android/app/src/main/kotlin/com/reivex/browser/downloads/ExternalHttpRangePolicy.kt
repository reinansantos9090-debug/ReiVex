package com.reivex.browser.downloads

internal const val EXTERNAL_HTTP_HANDOFF = "externalHttpHandoff"

/** An advertised range capability is not evidence that a handoff URL is reusable.
 * Preserve a successful response when the exact external resource is not an ordinary,
 * unsigned, non-redirected direct file. No new security or authentication exceptions.
 */
internal object ExternalHttpRangePolicy {
    fun keepResponse(externalHandoff: Boolean, source: String, resolved: String): Boolean {
        if (!externalHandoff) return false
        val uri = runCatching { DownloadHttp.validateUrl(source) }.getOrNull() ?: return true
        val direct = DownloadSourceSelection.kind(source) in setOf(
            DownloadSourceSelection.Kind.DIRECT_FILE, DownloadSourceSelection.Kind.ORDINARY_FILE)
        return !direct || uri.rawQuery != null || DownloadSignedLinkPolicy.avoidPrefetch(source) ||
            source != resolved
    }
}
