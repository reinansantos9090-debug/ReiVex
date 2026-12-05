package com.reivex.browser.downloads

import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import org.json.JSONObject
import com.reivex.browser.downloads.DownloadRetryHistoryPolicy.Failure

internal const val DOWNLOAD_RETRY_HISTORY = "retryHistoryV1"

internal fun JSONObject.appendDownloadRetryHistory(event: DownloadRetryHistoryPolicy.Event) {
    DownloadRetryHistoryPolicy.append(optString(DOWNLOAD_RETRY_HISTORY), optLong("generation"), event)
        ?.let { put(DOWNLOAD_RETRY_HISTORY, it) }
}

internal fun classifyRetryHistoryFailure(error: Exception, status: Int, storage: Boolean): Failure = when {
    storage -> Failure.STORAGE
    status in 100..599 -> Failure.HTTP_STATUS
    error is SSLException -> Failure.TLS
    error is UnknownHostException -> Failure.DNS
    error is SocketTimeoutException -> Failure.TIMEOUT
    error is EOFException -> Failure.EARLY_EOF
    error is SocketException -> Failure.CONNECTION
    error is DownloadSessionUnavailableException -> Failure.SESSION
    error is RestrictedDownloadRedirect || error is SecurityException ||
        error is DownloadCaptureGuard.Rejected -> Failure.POLICY
    else -> Failure.OTHER
}
