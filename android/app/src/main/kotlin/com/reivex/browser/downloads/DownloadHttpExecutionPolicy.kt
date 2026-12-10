package com.reivex.browser.downloads

internal const val DOWNLOAD_HTTP_EXECUTION = "downloads.http_execution"

internal enum class DownloadHttpExecution {
    EXISTING, CLASSIC, SMART, TURBO;

    companion object {
        fun from(value: String?): DownloadHttpExecution = entries.firstOrNull { it.name == value } ?: EXISTING
    }
}

internal data class HttpRangeTuning(val workers: Int, val preferredPart: String)

/** Attempt-local controller. Never alters network, host, memory or speed limits. */
internal class DownloadTurboTuning(maximum: Int, val originalPart: String, private val metered: Boolean) {
    private val ceiling = maximum.coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS)
    private var workers = minOf(ceiling, if (metered) 2 else 4)
    private var stableWorkers = workers
    private var stableRate = 0.0
    private var seen = 0
    private var rateSum = 0.0
    private var hold = 0
    private var part = originalPart.takeIf { it in downloadHttpPartChoices } ?: "1"
    val current get() = HttpRangeTuning(workers, part)

    fun record(bytes: Long, elapsedMillis: Long, remaining: Long) {
        // Small final waves and unreliable sub-clock readings are not a network sample.
        if (bytes < workers * 256L * 1024 || elapsedMillis < 15 || remaining < 4L * 1024 * 1024) return
        seen++
        rateSum += bytes.toDouble() / elapsedMillis
        if (seen < 2) return
        val rate = rateSum / seen
        seen = 0
        rateSum = 0.0
        if (workers != stableWorkers) {
            if (rate >= stableRate * 1.12) {
                stableWorkers = workers
                stableRate = rate
            } else {
                workers = stableWorkers
                hold = 3
            }
            return
        }
        if (stableRate > 0 && rate < stableRate * 0.55 && workers > 1) {
            workers = (workers / 2).coerceAtLeast(1)
            stableWorkers = workers
            stableRate = 0.0
            hold = 2
            part = originalPart.takeIf { it in downloadHttpPartChoices } ?: "1"
            return
        }
        stableRate = rate
        if (hold > 0) {
            hold--
            return
        }
        val step = if (metered) 1 else maxOf(1, workers / 2)
        if (ceiling > workers) workers = minOf(ceiling, workers + step)
        else if (!metered && elapsedMillis >= 500 && part == "1") {
            // More work per request amortizes per-request latency; the wave budget still applies.
            part = "2"
            stableRate = 0.0
            hold = 2
        }
    }
}
