package com.reivex.browser.downloads

internal const val DOWNLOAD_WIFI_RATE = "downloads.wifi_rate_kib"
internal const val DOWNLOAD_CELLULAR_RATE = "downloads.cellular_rate_kib"

internal fun readDownloadNetworkRate(value: String?): Long =
    value?.toIntOrNull()?.takeIf { it in downloadableItemRates }?.times(1024L) ?: 0L

/** Additional shared limit for all HTTP bodies, not a new or per-connection budget. */
internal fun effectiveDownloadNetworkLimit(
    existingLimit: Long,
    wifiLimit: Long,
    cellularLimit: Long,
    wifi: Boolean,
    cellular: Boolean,
    transportUnknown: Boolean,
): Long {
    fun combine(current: Long, additional: Long): Long = when {
        additional <= 0L -> current
        current <= 0L -> additional
        else -> minOf(current, additional)
    }
    val withWifi = if (wifi || transportUnknown) combine(existingLimit, wifiLimit) else existingLimit
    return if (cellular || transportUnknown) combine(withWifi, cellularLimit) else withWifi
}
