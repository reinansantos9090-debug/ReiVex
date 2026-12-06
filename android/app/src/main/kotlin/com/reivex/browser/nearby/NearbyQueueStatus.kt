package com.reivex.browser.nearby

import com.reivex.browser.downloads.DownloadItem
import org.json.JSONObject

/** Aggregate-only v1 payload. Deliberately has no per-download identifiers or labels. */
internal data class NearbyQueueStatus(
    val active: Int,
    val queued: Int,
    val finishing: Int,
    val paused: Int,
    val completed: Int,
    val failed: Int,
    val cancelled: Int,
    val bytesPerSecond: Long?,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", VERSION)
        .put("active", active)
        .put("queued", queued)
        .put("finishing", finishing)
        .put("paused", paused)
        .put("completed", completed)
        .put("failed", failed)
        .put("cancelled", cancelled)
        .put("bytesPerSecond", bytesPerSecond ?: JSONObject.NULL)

    companion object {
        const val VERSION = 1
        fun fromJson(json: JSONObject): NearbyQueueStatus? {
            val expectedKeys = setOf("version", "active", "queued", "finishing", "paused", "completed", "failed", "cancelled", "bytesPerSecond")
            if (json.keys().asSequence().toSet() != expectedKeys) return null
            if (json.optInt("version", -1) != VERSION) return null
            fun count(key: String) = json.optInt(key, -1).takeIf { it in 0..MAX_COUNT }
            val values = listOf("active", "queued", "finishing", "paused", "completed", "failed", "cancelled")
                .map { count(it) ?: return null }
            val rawRate = json.opt("bytesPerSecond")
            val rate = if (rawRate == JSONObject.NULL) null else (rawRate as? Number)?.toLong()?.takeIf { it in 0..MAX_RATE } ?: return null
            return NearbyQueueStatus(values[0], values[1], values[2], values[3], values[4], values[5], values[6], rate)
        }

        private const val MAX_COUNT = 1_000_000
        private const val MAX_RATE = 1_000_000_000_000L
    }
}

internal object NearbyQueueStatusPolicy {
    fun snapshot(items: List<DownloadItem>): NearbyQueueStatus {
        var active = 0; var queued = 0; var finishing = 0; var paused = 0
        var completed = 0; var failed = 0; var cancelled = 0; var rate = 0L; var rateKnown = true
        items.forEach { item ->
            when (item.state) {
                "DOWNLOADING" -> {
                    active++
                    val raw = item.json.opt("speed")
                    val measured = (raw as? Number)?.toLong()?.takeIf { it > 0 }
                    if (measured == null) rateKnown = false else rate += measured.coerceAtMost(Long.MAX_VALUE - rate)
                }
                "QUEUED", "WAITING" -> queued++
                "VERIFYING", "SAVING" -> finishing++
                "PAUSED" -> paused++
                "COMPLETE" -> completed++
                "ERROR", "CORRUPT" -> failed++
                "CANCELLED" -> cancelled++
            }
        }
        return NearbyQueueStatus(active, queued, finishing, paused, completed, failed, cancelled, rate.takeIf { rateKnown })
    }
}
