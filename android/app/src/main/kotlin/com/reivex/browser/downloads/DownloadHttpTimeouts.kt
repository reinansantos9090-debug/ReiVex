package com.reivex.browser.downloads

import java.net.URI
import org.json.JSONObject

internal const val DEFAULT_DOWNLOAD_HTTP_CONNECT_MS = 20_000
internal const val DEFAULT_DOWNLOAD_HTTP_READ_MS = 25_000
internal const val MIN_DOWNLOAD_HTTP_TIMEOUT_SECONDS = 1
internal const val MAX_DOWNLOAD_HTTP_TIMEOUT_SECONDS = 30
internal const val DOWNLOAD_TIMEOUTS_OTHER_SOURCE = "httpTimeoutsOtherSource"
private const val CONNECT_SECONDS = "httpConnectTimeoutSeconds"
private const val READ_SECONDS = "httpReadTimeoutSeconds"

internal data class DownloadHttpTimeoutOverrides(
    val connectSeconds: Int? = null,
    val readSeconds: Int? = null,
) {
    init {
        require(connectSeconds == null || connectSeconds in MIN_DOWNLOAD_HTTP_TIMEOUT_SECONDS..MAX_DOWNLOAD_HTTP_TIMEOUT_SECONDS)
        require(readSeconds == null || readSeconds in MIN_DOWNLOAD_HTTP_TIMEOUT_SECONDS..MAX_DOWNLOAD_HTTP_TIMEOUT_SECONDS)
    }

    val connectMillis: Int get() = connectSeconds?.times(1000) ?: DEFAULT_DOWNLOAD_HTTP_CONNECT_MS
    val readMillis: Int get() = readSeconds?.times(1000) ?: DEFAULT_DOWNLOAD_HTTP_READ_MS

    fun writeTo(row: JSONObject) {
        if (connectSeconds == null) row.remove(CONNECT_SECONDS) else row.put(CONNECT_SECONDS, connectSeconds)
        if (readSeconds == null) row.remove(READ_SECONDS) else row.put(READ_SECONDS, readSeconds)
    }

    companion object {
        val Default = DownloadHttpTimeoutOverrides()

        fun readFrom(row: JSONObject): DownloadHttpTimeoutOverrides {
            fun read(key: String): Int? = when (val raw = row.opt(key)) {
                is Int -> raw.takeIf(::validOption)
                is Long -> raw.takeIf { it in MIN_DOWNLOAD_HTTP_TIMEOUT_SECONDS.toLong()..MAX_DOWNLOAD_HTTP_TIMEOUT_SECONDS.toLong() }?.toInt()
                else -> null
            }
            return DownloadHttpTimeoutOverrides(read(CONNECT_SECONDS), read(READ_SECONDS))
        }

        private fun validOption(value: Int) =
            value in MIN_DOWNLOAD_HTTP_TIMEOUT_SECONDS..MAX_DOWNLOAD_HTTP_TIMEOUT_SECONDS
    }
}

internal fun isUnrelatedHttpTimeoutSource(uri: URI): Boolean =
    !uri.scheme.equals("http", true) && !uri.scheme.equals("https", true) ||
        uri.path.orEmpty().let { it.endsWith(".m3u8", true) || it.endsWith(".mpd", true) }

internal fun JSONObject.hasOrdinaryHttpTimeoutRow(): Boolean =
    !optBoolean(DOWNLOAD_WEBDAV_SOURCE) && !optBoolean(DOWNLOAD_TIMEOUTS_OTHER_SOURCE) &&
        !optBoolean("hls") && !optBoolean("adaptiveDash") && !has("playerCapture")

internal fun JSONObject.canEditOrdinaryHttpTimeouts(): Boolean =
    hasOrdinaryHttpTimeoutRow() && optString("state") in editableItemRateStates

/** A decrypted request is authoritative even for old rows without a source-kind hint. */
internal fun JSONObject.supportsOrdinaryHttpTimeouts(request: JSONObject): Boolean {
    if (!hasOrdinaryHttpTimeoutRow() || request.has(DOWNLOAD_WEBDAV_SCOPE) || request.has("metalinkSources")) return false
    val url = runCatching { DownloadHttp.validateUrl(request.getString("url")) }.getOrNull() ?: return false
    return !isUnrelatedHttpTimeoutSource(url)
}
