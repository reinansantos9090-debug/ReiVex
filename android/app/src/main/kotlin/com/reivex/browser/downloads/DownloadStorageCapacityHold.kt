package com.reivex.browser.downloads

/** A disk-space pause, not a failed network attempt. Persist only local volume and destination identity. */
internal data class DownloadStorageCapacityHold(
    val binding: Binding,
    val requiredFreeBytes: Long,
    val nextCheckAtMillis: Long,
) {
    init { require(requiredFreeBytes > 0 && nextCheckAtMillis > 0) }

    enum class Volume { PRIVATE, EXPLICIT_PRIMARY }
    data class Binding(val generation: Long, val volume: Volume, val destinationKey: String) {
        init { require(generation >= 0 && destinationKey.matches(Regex("[a-z0-9]{64}"))) }
    }

    fun delayUntilCheck(nowMillis: Long): Long {
        // A wall-clock rollback larger than this interval merits one new measurement, not a long wait.
        if (nowMillis <= 0 || nextCheckAtMillis <= nowMillis) return 0
        return (nextCheckAtMillis - nowMillis).takeIf { it <= CHECK_INTERVAL_MS } ?: 0
    }

    fun afterCheck(nowMillis: Long, freeBytes: Long?): DownloadStorageCapacityHold? =
        if (freeBytes != null && freeBytes >= requiredFreeBytes) null else create(binding, requiredFreeBytes, nowMillis)

    companion object {
        const val CHECK_INTERVAL_MS = 60_000L
        fun create(binding: Binding, requiredFreeBytes: Long, nowMillis: Long) =
            DownloadStorageCapacityHold(
                binding, requiredFreeBytes,
                nowMillis.coerceIn(1L, Long.MAX_VALUE - CHECK_INTERVAL_MS) + CHECK_INTERVAL_MS,
            )

        fun requiredFreeBytes(pendingBytes: Long, reserveBytes: Long): Long {
            val reserve = reserveBytes.coerceAtLeast(0L)
            return reserve + pendingBytes.coerceIn(0L, Long.MAX_VALUE - reserve)
        }
    }
}
