package com.reivex.browser.downloads

import java.io.IOException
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

internal const val DOWNLOAD_DNS_RETRY_LIMIT = 12

/** A host that never resolved and delivered nothing is a dead/derived host,
 * not unstable network: stop after a bounded number of attempts so the item
 * reaches ERROR (where link renewal is offered) instead of WAITING forever. */
internal fun downloadDnsRetryExhausted(attempts: Int, receivedBytes: Long, dnsFailure: Boolean): Boolean =
    dnsFailure && receivedBytes == 0L && attempts > DOWNLOAD_DNS_RETRY_LIMIT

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

/** A truncated transport body can be downloaded again without changing validated range geometry. */
internal fun checkHlsResponseBody(received: Long, contentLength: Long, rangeLength: Long?) {
    if (received <= 0 || (contentLength >= 0 && received != contentLength) ||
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
