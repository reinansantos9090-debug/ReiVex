package com.reivex.browser.torrent

import org.json.JSONObject

/** A task can only lower a global ceiling. Null means inherit, not opt into seeding. */
internal data class TorrentTaskSeedLimits(val ratioPercent: Int? = null, val minutes: Int? = null) {
    init {
        require(ratioPercent == null || ratioPercent in 1..MAX_RATIO)
        require(minutes == null || minutes in 1..MAX_MINUTES)
    }

    fun effective(global: TorrentOptions): TorrentOptions {
        if (ratioPercent == null && minutes == null) return global
        return global.copy(
            seedRatioPercent = ceiling(global.seedRatioPercent, ratioPercent),
            seedMinutes = ceiling(global.seedMinutes, minutes),
        )
    }

    fun encode(): JSONObject? = if (ratioPercent == null && minutes == null) null
        else JSONObject().put("ratio", ratioPercent).put("minutes", minutes)

    companion object {
        const val MAX_RATIO = 10_000
        const val MAX_MINUTES = 10_080

        fun decode(raw: JSONObject?): TorrentTaskSeedLimits = TorrentTaskSeedLimits(
            raw.positive("ratio", MAX_RATIO), raw.positive("minutes", MAX_MINUTES),
        )

        fun fromFields(ratio: String, minutes: String): TorrentTaskSeedLimits? {
            val ratioValue = ratio.trim().takeIf(String::isNotEmpty)?.let {
                it.toIntOrNull()?.takeIf { value -> value in 1..MAX_RATIO } ?: return null
            }
            val minutesValue = minutes.trim().takeIf(String::isNotEmpty)?.let {
                it.toIntOrNull()?.takeIf { value -> value in 1..MAX_MINUTES } ?: return null
            }
            return TorrentTaskSeedLimits(ratioValue, minutesValue)
        }

        private fun ceiling(global: Int, individual: Int?): Int = when {
            individual == null -> global
            global == 0 -> individual
            else -> minOf(global, individual)
        }

        private fun JSONObject?.positive(field: String, maximum: Int): Int? = when (val value = this?.opt(field)) {
            is Int -> value.takeIf { it in 1..maximum }
            is Long -> value.takeIf { it in 1L..maximum.toLong() }?.toInt()
            else -> null
        }
    }
}
