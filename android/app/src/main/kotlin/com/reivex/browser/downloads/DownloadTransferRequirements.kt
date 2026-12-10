package com.reivex.browser.downloads

import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.annotation.RequiresApi

internal const val DOWNLOAD_WIFI_TRANSPORT_ONLY = "downloads.wifi_transport_only"

internal const val DOWNLOAD_CHARGING_ONLY = "downloads.charging_only"
internal const val DOWNLOAD_PAUSE_LOW_BATTERY = "downloads.pause_low_battery"
internal const val DOWNLOAD_REQUIRE_VPN = "downloads.require_vpn"
internal const val DOWNLOAD_LOW_BATTERY_PERCENT = 20
internal const val DOWNLOAD_BATTERY_THRESHOLD = "downloads.low_battery_threshold_percent"
internal val downloadBatteryThresholds = listOf(10, 15, 20, 25, 30, 40, 50)

internal fun readDownloadBatteryThreshold(raw: String?): Int =
    raw?.toIntOrNull()?.takeIf { it in downloadBatteryThresholds } ?: DOWNLOAD_LOW_BATTERY_PERCENT

internal enum class DownloadRequirement(val message: String) {
    WIFI("Aguardando conexão Wi-Fi"),
    CELLULAR("Aguardando conexão por dados móveis"),
    WIFI_OR_MOBILE("Aguardando Wi-Fi ou dados móveis"),
    UNMETERED("Aguardando rede sem medição"),
    CHARGING("Aguardando o aparelho carregar"),
    LOW_BATTERY("Aguardando o nível mínimo de bateria"),
    VPN("Aguardando uma VPN ativa"),
}

/** Transfer constraints are opt-in; network cost, battery and VPN state stay distinct. */
internal fun blockedDownloadRequirement(
    unmeteredOnly: Boolean,
    unmetered: Boolean,
    chargingOnly: Boolean,
    charging: Boolean,
    // Keep Wi-Fi in the fifth and sixth positions for existing callers.
    wifiOnly: Boolean = false,
    wifi: Boolean = false,
    pauseOnLowBattery: Boolean = false,
    batteryPercent: Int? = null,
    requireVpn: Boolean = false,
    vpnActive: Boolean = false,
    lowBatteryThreshold: Int = DOWNLOAD_LOW_BATTERY_PERCENT,
    cellularOnly: Boolean = false,
    cellular: Boolean = false,
    wifiOrCellularOnly: Boolean = false,
): DownloadRequirement? = when {
    wifiOnly && !wifi -> DownloadRequirement.WIFI
    cellularOnly && (!cellular || wifi) -> DownloadRequirement.CELLULAR
    wifiOrCellularOnly && !wifi && !cellular -> DownloadRequirement.WIFI_OR_MOBILE
    unmeteredOnly && !unmetered -> DownloadRequirement.UNMETERED
    chargingOnly && !charging -> DownloadRequirement.CHARGING
    // Unknown battery state fails closed when explicitly requested. Charging
    // is an exception so an unavailable percentage cannot strand a plugged-in device.
    pauseOnLowBattery && !charging && (batteryPercent == null || batteryPercent < lowBatteryThreshold) ->
        DownloadRequirement.LOW_BATTERY
    // This verifies Android's active network transport only; it cannot establish
    // that a split-tunnel VPN routes this particular app through its tunnel.
    requireVpn && !vpnActive -> DownloadRequirement.VPN
    else -> null
}

/** Keep a thermal hold separate from requirements that cancel active HTTP work. */
internal enum class ThermalDownloadAdmission {
    ALLOW, KEEP_ACTIVE, DEFER_IDLE,
}

internal fun thermalDownloadAdmission(
    enabled: Boolean,
    sdk: Int,
    hasCandidate: Boolean,
    hasActive: Boolean,
    readStatus: () -> Int?,
): ThermalDownloadAdmission {
    if (!enabled || sdk < Build.VERSION_CODES.Q || !hasCandidate) return ThermalDownloadAdmission.ALLOW
    // Android reports ordinal thermal severity, not a hardware temperature.
    // An absent or unrecognised signal must not strand a user's queue.
    val status = readStatus() ?: return ThermalDownloadAdmission.ALLOW
    if (status !in PowerManager.THERMAL_STATUS_SEVERE..PowerManager.THERMAL_STATUS_SHUTDOWN)
        return ThermalDownloadAdmission.ALLOW
    return if (hasActive) ThermalDownloadAdmission.KEEP_ACTIVE else ThermalDownloadAdmission.DEFER_IDLE
}

@RequiresApi(Build.VERSION_CODES.Q)
internal fun readDownloadThermalStatus(context: Context): Int? = try {
    context.getSystemService(PowerManager::class.java)?.currentThermalStatus
} catch (_: RuntimeException) {
    null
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

/** Skip speculative ranges in any single-stream or fallback mode. The resume path owns Range at positive offsets. */
internal fun preferNewDownloadRange(offset: Long, connectionCount: Int, parallelDisabled: Boolean = false): Boolean =
    offset == 0L && connectionCount > 1 && !parallelDisabled

internal const val DOWNLOAD_EXTERNAL_INITIAL_GET = "externalInitialGet"

/** Keep the first external handoff response rather than spending it on a discarded range. */
internal fun keepInitialExternalResponse(offset: Long, externalInitialGet: Boolean): Boolean =
    offset == 0L && externalInitialGet
