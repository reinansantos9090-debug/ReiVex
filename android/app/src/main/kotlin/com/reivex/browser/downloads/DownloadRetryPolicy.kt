package com.reivex.browser.downloads

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal const val DOWNLOAD_RETRY_MINIMUM_SECONDS = "downloads.retry_minimum_seconds"
internal val DOWNLOAD_RETRY_INTERVALS_SECONDS = listOf(0,10,30,60,120,300)

internal fun readDownloadRetryMinimum(raw: String?): Long =
    raw?.toIntOrNull()?.takeIf { it in DOWNLOAD_RETRY_INTERVALS_SECONDS }?.times(1000L) ?: 0L

internal fun downloadRetryLimitReached(
    attempts: Int,
    retryable: Boolean,
    storageFailure: Boolean,
    configuredNetworkLimit: Int,
): Boolean = retryable && if (storageFailure)
    attempts > DOWNLOAD_STORAGE_RETRY_LIMIT
else configuredNetworkLimit > 0 && attempts > configuredNetworkLimit

/**
 * A source that never delivered a single byte must not retry forever.
 * DNS failures (dead/rotated host, including a derived CDN resource),
 * anti-SSRF destination blocks and plain-IOException failures at zero bytes
 * (empty/invalid HLS segment body, redirect loop, HTTP protocol error) are
 * not congestion: repeating the identical request keeps failing the same
 * way, so after the same finite budget storage failures already had, the
 * job becomes ERROR and the user gets "Retomar"/"Atualizar link" plus the
 * real cause on the card instead of an eternal WAITING at 0 B. Typed
 * network failures (timeout, refused, reset, TLS, EOF) and server-asked
 * waits (429/5xx) keep the ordinary retry policy: those are the network
 * coming back, not a broken source. Any confirmed progress also keeps the
 * ordinary (possibly unlimited) policy, and a manual resume resets the
 * attempt counter in the store.
 */
internal const val DOWNLOAD_NO_PROGRESS_RETRY_LIMIT = 12

internal fun downloadDeterministicFailure(error: Exception): Boolean {
    var current: Throwable? = error
    var remaining = 12
    while (current != null && remaining-- > 0) {
        when (current) {
            is UnknownHostException, is DownloadDestinationBlockedFailure -> return true
            // The network itself, or the server asking to wait: not capped.
            is SocketTimeoutException, is ConnectException, is SocketException,
            is SSLException, is EOFException, is DownloadRetryableHttpFailure,
            is DownloadStorageFailure -> return false
        }
        current = current.cause
    }
    return error is IOException
}

internal fun downloadNoProgressRetryExhausted(
    attempts: Int,
    receivedBytes: Long,
    error: Exception,
): Boolean = receivedBytes <= 0L && attempts > DOWNLOAD_NO_PROGRESS_RETRY_LIMIT &&
    downloadDeterministicFailure(error)

/**
 * Deterministic failures at the same progress mark must not retry
 * forever just because some bytes already landed (the segment-5 case:
 * 4 good HLS parts, then the same unknown binary every cycle). Any
 * progress advance resets the streak, so a long download with scattered
 * failures is never capped; transient network failures pause the streak
 * without resetting it. Manual resume clears it in the store.
 */
internal const val DOWNLOAD_DETERMINISTIC_RETRY_LIMIT = 12

internal fun downloadDeterministicStreak(
    previousStreak: Int,
    previousMark: String?,
    mark: String,
    error: Exception,
): Int = when {
    !downloadDeterministicFailure(error) -> previousStreak
    previousMark != mark -> 1
    else -> previousStreak + 1
}

internal fun downloadDeterministicRetryExhausted(streak: Int): Boolean =
    streak > DOWNLOAD_DETERMINISTIC_RETRY_LIMIT

/**
 * Future deadline that explains why a QUEUED/WAITING job has not started
 * yet (retry backoff or a server-requested wait), or null when the job is
 * already eligible. Display only; admission keeps using the same fields.
 */
internal fun downloadQueueWaitUntil(
    state: String,
    nextAttempt: Long,
    serverRetryUntil: Long,
    nowMillis: Long,
): Long? {
    if (state != "QUEUED" && state != "WAITING") return null
    return maxOf(nextAttempt, serverRetryUntil).takeIf { it > nowMillis }
}

internal fun downloadQueueDeadlineAt(earliestStart: Long,nextAttempt: Long,serverRetryUntil: Long): Long =
    maxOf(earliestStart.coerceAtLeast(0L),nextAttempt.coerceAtLeast(0L),serverRetryUntil.coerceAtLeast(0L))

internal const val DOWNLOAD_SERVER_RETRY_UNTIL = "serverRetryUntil"

internal fun protectedDownloadRetryUntil(state: String, nextAttempt: Long, status: Int, recordedDeadline: Long = 0L): Long {
    if (state !in setOf("WAITING", "PAUSED", "ERROR", "QUEUED", "DOWNLOADING")) return 0L
    if (recordedDeadline > 0L) return recordedDeadline
    // Older rows recorded 429/503 and their combined next-attempt time only.
    return if (status == 429 || status == 503) nextAttempt.coerceAtLeast(0L) else 0L
}

internal class DownloadRetryWait : IllegalStateException("O servidor pediu para aguardar antes de tentar novamente.")

/** Respect standards-defined server retry limits without blocking a transfer thread. */
internal class DownloadRetryableHttpFailure(
    val status:Int,
    val retryAfter:String?
):IOException("Servidor respondeu HTTP $status")

internal fun throwIfRetryableDownloadHttpStatus(status: Int, retryAfter: () -> String?) {
    if (status == 408 || status == 425 || status == 429 || status in 500..599)
        throw DownloadRetryableHttpFailure(status, retryAfter())
}

/**
 * A definitive HTTP refusal from an adaptive (HLS/DASH) resource. Carries the
 * status so the engine records it exactly like a direct download: 401/403/
 * 404/410 end in ERROR with the renew-link action instead of losing the code
 * (HLS) or retrying forever (DASH/split). Retryable statuses never reach
 * here; [throwIfRetryableDownloadHttpStatus] runs first.
 */
internal class DownloadPermanentHttpFailure(
    val status: Int,
    resource: String,
) : IOException(
    if (status in setOf(401, 403, 404, 410))
        "Servidor respondeu HTTP $status para $resource. O link pode ter expirado; capture o vídeo novamente ou atualize o link."
    else
        "Servidor respondeu HTTP $status para $resource."
)

/** Require the exact success status of an adaptive resource, preserving any refusal code. */
internal fun requireAdaptiveHttpStatus(status: Int, expected: Int, resource: String) {
    if (status == expected) return
    if (status !in 100..599) throw IOException("Resposta HTTP inválida para $resource")
    throw DownloadPermanentHttpFailure(status, resource)
}

/** A truncated transport body can be downloaded again without changing validated range geometry. */
internal fun checkHlsResponseBody(received: Long, contentLength: Long, rangeLength: Long?) {
    // An empty 200 body is a distinct, common CDN refusal shape (hotlink /
    // anti-bot gate answering success with nothing); name it instead of
    // folding it into the generic truncation text.
    if (received <= 0L)
        throw IOException("O servidor respondeu sem entregar nenhum dado do segmento HLS (resposta vazia)")
    if ((contentLength >= 0 && received != contentLength) ||
        (rangeLength != null && received != rangeLength)
    ) throw IOException("Segmento HLS incompleto")
}

internal object DownloadRetryPolicy {
    private const val MAX_RETRY_MS=24L*60*60*1000

    fun retryAfterDelay(header:String?,nowMillis:Long):Long? {
        if(header.isNullOrBlank() || header.length>128)return null
        val value=header.trim()
        val seconds=value.toLongOrNull()
        if(seconds!=null)
            return (seconds.coerceIn(0L,86400L)*1000L)
        return runCatching {
            val fmt=SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz",Locale.US).apply {
                timeZone=TimeZone.getTimeZone("GMT")
                isLenient=false
            }
            val date=fmt.parse(value) ?: return@runCatching null
            (date.time-nowMillis).coerceIn(0,MAX_RETRY_MS)
        }.getOrNull()
    }

    fun nextAttempt(attempts:Int,id:String,header:String?,nowMillis:Long,minimumDelayMs:Long=0L):Long {
        val step=(2000L * (1L shl attempts.coerceIn(0,5))).coerceAtMost(60_000L)
        // Small deterministic jitter spreads simultaneous retries after a network outage.
        val jitter=((id.hashCode().toLong() and 0xffffL)%((step/5)+1))
        val localDelay=maxOf(step,minimumDelayMs.coerceIn(0L,300_000L))+jitter
        val allowed=retryAfterDelay(header,nowMillis) ?: 0L
        return nowMillis+maxOf(localDelay,allowed)
    }
}
