package com.reivex.browser.downloads

import org.json.JSONObject

internal const val DOWNLOAD_WEBDAV_SCOPE = "webDavScope"
internal const val DOWNLOAD_WEBDAV_SOURCE = "webDavSource"
internal const val DOWNLOAD_EXPLICIT_COPY = "explicitCopy"

internal fun JSONObject.isExplicitDownloadCopy(): Boolean = optBoolean(DOWNLOAD_EXPLICIT_COPY)

internal data class DownloadCopySettings(
    val queueGroupId: String,
    val connections: Int,
    val rateKiB: Int,
    val httpTimeouts: DownloadHttpTimeoutOverrides = DownloadHttpTimeoutOverrides.Default,
)

internal fun downloadCopyEligibleState(row: JSONObject): Boolean =
    row.optString("state") in setOf("COMPLETE", "PAUSED", "ERROR", "CORRUPT", "QUEUED", "WAITING", "DOWNLOADING") &&
        !row.optBoolean(DOWNLOAD_WEBDAV_SOURCE) && !row.hasReviewedRemoteMarker() && !row.optBoolean("hls") && !row.optBoolean("adaptiveDash") && !row.has("playerCapture")

internal fun downloadSourceMayBeCopied(row: JSONObject, source: JSONObject, profileBound: Boolean, url: String): Boolean {
    if (!downloadCopyEligibleState(row) || profileBound || source.has("metalinkSources") || source.has(DOWNLOAD_WEBDAV_SCOPE) ||
        source.optJSONObject("headers")?.length() != 0 || url.length > 16384) return false
    val parsed = runCatching { DownloadHttp.validateUrl(url) }.getOrNull() ?: return false
    // A query string or URI credentials can carry a reusable access token. Do not
    // strip or rewrite them, since that could fetch a different representation.
    return parsed.rawUserInfo == null && parsed.rawQuery == null && parsed.rawFragment == null
}

internal fun downloadCopyFilename(name: String, id: String): String {
    val safe = name.map { if (it == '/' || it == '\\' || it.isISOControl()) '_' else it }.joinToString("").trim()
    val dot = safe.lastIndexOf('.')
    val suffix = " (cópia ${id.take(8)})"
    val extension = safe.substring(dot.coerceAtLeast(0)).takeIf { dot > 0 && it.length in 2..16 }.orEmpty()
    val stem = safe.removeSuffix(extension).trim('.').ifBlank { "Download" }.take(200 - suffix.length - extension.length)
    return stem + suffix + extension
}
