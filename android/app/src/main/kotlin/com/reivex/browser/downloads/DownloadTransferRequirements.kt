package com.reivex.browser.downloads

internal const val DOWNLOAD_CHARGING_ONLY = "downloads.charging_only"

internal enum class DownloadRequirement(val message: String) {
    UNMETERED("Aguardando rede sem medição"),
    CHARGING("Aguardando o aparelho carregar"),
}

/** Both preferences are opt-in and do not infer a connection type from network cost. */
internal fun blockedDownloadRequirement(
    unmeteredOnly: Boolean, unmetered: Boolean, chargingOnly: Boolean, charging: Boolean,
): DownloadRequirement? = when {
    unmeteredOnly && !unmetered -> DownloadRequirement.UNMETERED
    chargingOnly && !charging -> DownloadRequirement.CHARGING
    else -> null
}

internal const val DOWNLOAD_ITEM_CONNECTIONS = "itemConnections"
internal val downloadConnectionChoices = listOf(1,2,4,8,16)

internal fun downloadConnectionCount(global: String?, override: Int): Int =
    if (override in downloadConnectionChoices) override else (global?.toIntOrNull() ?: 4).coerceIn(1,16)
