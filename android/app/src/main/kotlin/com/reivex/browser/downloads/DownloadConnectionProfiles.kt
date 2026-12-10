package com.reivex.browser.downloads

internal const val DOWNLOAD_NETWORK_SCOPE = "downloads.transport_mode"
internal const val DOWNLOAD_WIFI_PARTS = "downloads.wifi_parts"
internal const val DOWNLOAD_CELLULAR_PARTS = "downloads.cellular_parts"
internal const val DOWNLOAD_WIFI_PART_SIZE = "downloads.wifi_part_size"
internal const val DOWNLOAD_CELLULAR_PART_SIZE = "downloads.cellular_part_size"
internal const val DOWNLOAD_WIFI_PARALLEL = "downloads.wifi_parallel"
internal const val DOWNLOAD_CELLULAR_PARALLEL = "downloads.cellular_parallel"
internal const val DOWNLOAD_WIFI_RETRIES = "downloads.wifi_retries"
internal const val DOWNLOAD_CELLULAR_RETRIES = "downloads.cellular_retries"

internal enum class DownloadConnectionScope {
    LEGACY, WIFI, CELLULAR, BOTH;
    companion object {
        fun read(raw: String?): DownloadConnectionScope = entries.firstOrNull { it.name == raw } ?: LEGACY
    }
}

internal fun downloadConnectionProfileValue(
    wifi: Boolean, cellular: Boolean, wifiValue: Int?, cellularValue: Int?, default: Int,
): Int = when {
    wifi && !cellular -> wifiValue ?: default
    cellular && !wifi -> cellularValue ?: default
    else -> default
}

internal fun downloadedPositiveNetworkChoice(raw: String?, allowed: Iterable<Int>): Int? =
    raw?.toIntOrNull()?.takeIf { it in allowed }

internal suspend fun readDownloadNetworkOverrides(
    context: android.content.Context, prefs: ReiVexPreferences, wifiKey: String, cellularKey: String,
    allowed: Iterable<Int>, fallback: Int,
): Int {
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
    val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
    val wifi = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
    val cellular = caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true
    val key = when {
        wifi && !cellular -> wifiKey
        cellular && !wifi -> cellularKey
        else -> return fallback
    }
    return downloadedPositiveNetworkChoice(prefs.getPreference(key, ""), allowed) ?: fallback
}
