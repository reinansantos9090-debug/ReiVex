package com.reivex.browser.downloads

internal const val DOWNLOAD_CHARGING_ONLY = "downloads.charging_only"
internal const val DOWNLOAD_PAUSE_LOW_BATTERY = "downloads.pause_low_battery"
internal const val DOWNLOAD_REQUIRE_VPN = "downloads.require_vpn"
internal const val DOWNLOAD_LOW_BATTERY_PERCENT = 20

internal enum class DownloadRequirement(val message: String) {
    UNMETERED("Aguardando rede sem medição"),
    CHARGING("Aguardando o aparelho carregar"),
    LOW_BATTERY("Aguardando bateria acima de 20%"),
    VPN("Aguardando uma VPN ativa"),
}

/** Transfer constraints are opt-in; network cost, battery and VPN state stay distinct. */
internal fun blockedDownloadRequirement(
    unmeteredOnly: Boolean,
    unmetered: Boolean,
    chargingOnly: Boolean,
    charging: Boolean,
    pauseOnLowBattery: Boolean = false,
    batteryPercent: Int? = null,
    requireVpn: Boolean = false,
    vpnActive: Boolean = false,
): DownloadRequirement? = when {
    unmeteredOnly && !unmetered -> DownloadRequirement.UNMETERED
    chargingOnly && !charging -> DownloadRequirement.CHARGING
    // Unknown battery state fails closed when explicitly requested. Charging
    // is an exception so an unavailable percentage cannot strand a plugged-in device.
    pauseOnLowBattery && !charging && (batteryPercent == null || batteryPercent < DOWNLOAD_LOW_BATTERY_PERCENT) ->
        DownloadRequirement.LOW_BATTERY
    // This verifies Android's active network transport only; it cannot establish
    // that a split-tunnel VPN routes this particular app through its tunnel.
    requireVpn && !vpnActive -> DownloadRequirement.VPN
    else -> null
}

internal const val DOWNLOAD_ITEM_CONNECTIONS = "itemConnections"
internal val downloadConnectionChoices = listOf(1,2,4,8,16)

internal fun downloadConnectionCount(global: String?, override: Int): Int =
    if (override in downloadConnectionChoices) override else (global?.toIntOrNull() ?: 4).coerceIn(1,16)

internal const val DOWNLOAD_MINIMUM_SPLIT_MIB = "downloads.min_split_mib"
internal val downloadMinimumSplitChoices = listOf("4", "16", "32", "64")

internal fun meetsDownloadSplitThreshold(totalBytes: Long, preference: String?): Boolean {
    val mib = preference?.takeIf { it in downloadMinimumSplitChoices }?.toInt() ?: 4
    return totalBytes >= mib * 1024L * 1024L
}

/** Explicit per-file compatibility mode begins with a plain GET, not a speculative range. */
internal fun preferNewDownloadRange(offset: Long, connectionOverride: Int): Boolean =
    offset == 0L && connectionOverride != 1
