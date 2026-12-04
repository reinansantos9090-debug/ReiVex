package com.reivex.browser.downloads

internal const val DOWNLOAD_WIFI_TRANSPORT_ONLY = "downloads.wifi_transport_only"

internal const val DOWNLOAD_CHARGING_ONLY = "downloads.charging_only"

internal enum class DownloadRequirement(val message: String) {
    WIFI("Aguardando conexão Wi-Fi"),
    UNMETERED("Aguardando rede sem medição"),
    CHARGING("Aguardando o aparelho carregar"),
}

/** Both preferences are opt-in and do not infer a connection type from network cost. */
internal fun blockedDownloadRequirement(
    unmeteredOnly: Boolean, unmetered: Boolean, chargingOnly: Boolean, charging: Boolean,
    wifiOnly: Boolean = false, wifi: Boolean = false,
): DownloadRequirement? = when {
    wifiOnly && !wifi -> DownloadRequirement.WIFI
    unmeteredOnly && !unmetered -> DownloadRequirement.UNMETERED
    chargingOnly && !charging -> DownloadRequirement.CHARGING
    else -> null
}

internal const val DOWNLOAD_ITEM_CONNECTIONS = "itemConnections"
internal const val DOWNLOAD_MAX_HTTP_CONNECTIONS = 32
internal val downloadConnectionChoices = listOf(1,2,4,8,16,32)

internal fun downloadConnectionCount(global: String?, override: Int): Int =
    if (override in downloadConnectionChoices) override else
        (global?.toIntOrNull() ?: 4).coerceIn(1,DOWNLOAD_MAX_HTTP_CONNECTIONS)

internal const val DOWNLOAD_MINIMUM_SPLIT_MIB = "downloads.min_split_mib"
internal val downloadMinimumSplitChoices = listOf("4", "16", "32", "64")

internal fun meetsDownloadSplitThreshold(totalBytes: Long, preference: String?): Boolean {
    val mib = preference?.takeIf { it in downloadMinimumSplitChoices }?.toInt() ?: 4
    return totalBytes >= mib * 1024L * 1024L
}

internal fun serverConfirmsParallelRanges(
    status: Int, acceptRanges: String?, initialRange: DownloadHttp.Range?,
    total: Long, contentLength: Long,
): Boolean =
    acceptRanges.equals("bytes", true) ||
        (status == 206 && initialRange?.let {
            it.start == 0L && it.total == total &&
                contentLength == it.end - it.start + 1
        } == true)

/** Explicit per-file compatibility mode begins with a plain GET, not a speculative range. */
internal fun preferNewDownloadRange(offset: Long, connectionOverride: Int): Boolean =
    offset == 0L && connectionOverride != 1
