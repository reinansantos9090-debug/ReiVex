package com.reivex.browser.downloads

internal const val DOWNLOAD_ADAPTIVE_CONNECTION_CAP = "adaptiveConnectionCap"

internal fun effectiveAdaptiveConnections(configured: Int, savedCap: Int, enabled: Boolean, manualOverride: Int): Int {
    val maximum = configured.coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS)
    if (!enabled || manualOverride in downloadConnectionChoices || savedCap !in 1..DOWNLOAD_MAX_HTTP_CONNECTIONS) {
        return maximum
    }
    return minOf(maximum, savedCap)
}

internal fun adaptiveConnectionsAfterOverload(
    configured: Int, savedCap: Int, enabled: Boolean, manualOverride: Int, status: Int,
): Int? {
    if (!enabled || manualOverride in downloadConnectionChoices || status !in setOf(429, 503)) return null
    val current = effectiveAdaptiveConnections(configured, savedCap, enabled, manualOverride)
    return (current / 2).coerceAtLeast(1).takeIf { current > 1 }
}

/** Shapes ranges to the explicit host ceiling without changing adaptive overload recovery. */
internal fun plannedAdaptiveRangeWorkers(
    current: Int, hostCap: Int, enabled: Boolean, manualOverride: Int, qualified: Boolean,
): Int {
    if (!enabled || manualOverride in downloadConnectionChoices || !qualified ||
        hostCap !in 2..DOWNLOAD_MAX_HTTP_CONNECTIONS) return current
    return minOf(current, hostCap)
}
