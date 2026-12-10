package com.reivex.browser.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONObject

internal const val DOWNLOAD_MOBILE_FILE_LIMIT = "downloads.cellular_file_limit_mib"
internal const val DOWNLOAD_MOBILE_FILE_HOLD = "mobileFileSizeHoldV1"
internal val downloadMobileFileLimitChoices = listOf(0, 10, 25, 50, 100, 250, 500, 1024, 2048)

internal fun readDownloadMobileFileLimit(value: String?): Long =
    value?.toIntOrNull()?.takeIf { it in downloadMobileFileLimitChoices }?.times(1024L * 1024L) ?: 0L

/** Unknown underlying transport (e.g. some VPNs) is restricted, not assumed to be Wi-Fi. */
internal fun restrictMobileFileSize(cellular: Boolean, wifi: Boolean, ethernet: Boolean): Boolean =
    cellular || !wifi && !ethernet

internal fun mobileFileSizeRestricted(context: Context): Boolean {
    val network = try {
        context.getSystemService(ConnectivityManager::class.java)?.let {
            it.getNetworkCapabilities(it.activeNetwork)
        }
    } catch (_: RuntimeException) { null }
    return restrictMobileFileSize(
        cellular = network?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true,
        wifi = network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true,
        ethernet = network?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true,
    )
}

internal fun verifiedMobileResponseSize(
    code: Int, length: String?, range: DownloadHttp.Range?, expectedStart: Long, transferEncoding: String?,
): Long? {
    val trimmed = length?.trim().orEmpty()
    val declaredLength = trimmed.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toLongOrNull()
    return when (code) {
        200 -> declaredLength?.takeIf { range == null &&
            (transferEncoding.isNullOrBlank() || transferEncoding.equals("identity", true)) }
        // A checked Content-Range states the total even when the body itself is framed as chunked.
        206 -> range?.total?.takeIf {
            range.start == expectedStart &&
                (length == null || declaredLength == range.end - range.start + 1)
        }
        else -> null
    }
}

internal fun mobileFileSizeBlocked(limit: Long, restricted: Boolean, verifiedSize: Long?): Boolean =
    limit > 0 && restricted && (verifiedSize == null || verifiedSize > limit)

/** Preserve queue identity, byte counts and retry deadlines. A hold is not an error or a new attempt. */
internal fun recordMobileFileSizeHold(row: JSONObject, bytes: Long?) {
    row.put(DOWNLOAD_MOBILE_FILE_HOLD, JSONObject()
        .put("signature", row.optString("signature")).put("generation", row.optLong("generation"))
        .put("size", bytes ?: -1L))
    row.put("state", "WAITING").put("speed", 0)
        .put("message", if (bytes == null) "Tamanho não confirmado. Aguardando Wi-Fi ou Ethernet."
            else "Arquivo acima do limite nos dados móveis. Aguardando Wi-Fi ou Ethernet.")
}

internal fun JSONObject.isWaitingForMobileFileSize(limit: Long, restricted: Boolean): Boolean {
    val hold = optJSONObject(DOWNLOAD_MOBILE_FILE_HOLD) ?: return false
    return hold.optString("signature") == optString("signature") &&
        hold.optLong("generation") == optLong("generation") &&
        mobileFileSizeBlocked(limit, restricted, hold.optLong("size", -1).takeIf { it >= 0 })
}

internal class MobileFileSizeDeferred(val verifiedSize: Long?) : Exception()

/** Shared between parallel part readers; a large/unknown file cannot keep reading after a network switch. */
internal class MobileFileSizeGuard(
    private val limit: Long,
    private val elapsed: () -> Long,
    private val restricted: () -> Boolean,
) {
    private var checkedAt = Long.MIN_VALUE
    private var lastRestricted = false

    @Synchronized
    fun check(verifiedSize: Long?, immediately: Boolean = false) {
        if (limit <= 0 || verifiedSize != null && verifiedSize <= limit) return
        val now = elapsed()
        if (immediately || checkedAt == Long.MIN_VALUE || now < checkedAt || now - checkedAt >= 250L) {
            lastRestricted = restricted()
            checkedAt = now
        }
        if (lastRestricted) throw MobileFileSizeDeferred(verifiedSize)
    }
}


/** Only declared finite byte ranges count as evidence. No bitrate estimates or extra requests. */
internal fun knownAdaptivePayloadBytes(lengths: Sequence<Long?>): Long? {
    var total = 0L
    for (length in lengths) {
        if (length == null || length <= 0L || total > Long.MAX_VALUE - length) return null
        total += length
    }
    return total.takeIf { it > 0 }
}


/** If the server sends bytes beyond the verified HTTP span, read at most one extra byte. */
internal class BoundedAdaptiveWireBody(
    input: java.io.InputStream,
    private val expected: Long?,
) : java.io.FilterInputStream(input) {
    var received: Long = 0
        private set

    override fun read(): Int = super.read().also { if (it >= 0) bump(1) }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val cap = expected?.let {
            val remaining = (it - received).coerceAtLeast(0)
            if (remaining >= length) length else (remaining + 1).toInt()
        } ?: length
        return super.read(buffer, offset, cap).also { if (it > 0) bump(it) }
    }

    private fun bump(count: Int) {
        received += count
        if (expected != null && received > expected)
            throw java.io.IOException("O corpo excedeu a faixa confirmada da transmissão")
    }
}
