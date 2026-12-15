package com.reivex.browser.downloads

import org.json.JSONObject
import java.net.URI

/** Automatic discovery needs player evidence, not merely a video extension/MIME. Manual links remain unrestricted. */
internal data class PlayerMediaCandidate(val url: String,val page: String,val frame: String,val duration: Double,
    val width: Int,val height: Int,val renderedWidth: Double,val renderedHeight: Double,
    val source: String,val receivedAt: Long = System.nanoTime()/1_000_000,
    val userEngaged: Boolean = false) {
    val area: Double get()=renderedWidth*renderedHeight
    fun evidence(): JSONObject = JSONObject().put("url",url).put("page",page).put("frame",frame).put("duration",duration)
        .put("width",width).put("height",height).put("renderedWidth",renderedWidth).put("renderedHeight",renderedHeight).put("source",source).put("userEngaged",userEngaged)
    companion object {
        fun parse(obj: JSONObject): PlayerMediaCandidate? = runCatching {
            val item=PlayerMediaCandidate(obj.getString("url"),obj.getString("page"),obj.getString("frame"),obj.getDouble("duration"),
                obj.getInt("width"),obj.getInt("height"),obj.getDouble("renderedWidth"),obj.getDouble("renderedHeight"),obj.getString("source"),
                userEngaged=obj.optBoolean("userEngaged"))
            if(eligible(item))item else null
        }.getOrNull()
        fun eligible(item: PlayerMediaCandidate): Boolean = runCatching {
            DownloadHttp.validateUrl(item.url);DownloadHttp.validateUrl(item.page)
            item.url.length<=16384 && item.page.length<=16384 && item.frame.length in 1..100 && item.source in setOf("video","hls") &&
                item.duration.isFinite() && item.duration > 0.0 &&
                item.width in 1..16384 && item.height in 1..16384 &&
                item.renderedWidth.isFinite() && item.renderedHeight.isFinite() &&
                !advertisementUrl(item.url) && confidence(item) != 0
        }.getOrDefault(false)

        // A visible, recently used player is stronger evidence than duration.
        // Otherwise retain the original conservative automatic-discovery path.
        /**
         * The persisted record deliberately omits signed media and page URLs.
         * The transfer guard only needs measurements validated at capture time.
         */
        fun parseStoredEvidence(obj: JSONObject): PlayerMediaEvidence? = runCatching {
            PlayerMediaEvidence(
                frame = obj.getString("frame"),
                duration = obj.getDouble("duration"),
                width = obj.getInt("width"),
                height = obj.getInt("height"),
                renderedWidth = obj.getDouble("renderedWidth"),
                renderedHeight = obj.getDouble("renderedHeight"),
                source = obj.getString("source"),
                userEngaged = obj.optBoolean("userEngaged"),
            ).takeIf { it.eligible() }
        }.getOrNull()

        fun confidence(item: PlayerMediaCandidate): Int =
            PlayerMediaEvidence(
                item.frame, item.duration, item.width, item.height,
                item.renderedWidth, item.renderedHeight, item.source, item.userEngaged,
            ).confidence()

        fun durationMatches(expected: Double, actual: Double): Boolean {
            if (!expected.isFinite() || !actual.isFinite() || expected <= 0 || actual <= 0) return false
            val tolerance = maxOf(if (expected >= 120) 10.0 else minOf(0.5, expected * 0.20), expected * 0.02)
            return kotlin.math.abs(expected - actual) <= tolerance
        }

        fun dimensionsMatch(expected: PlayerMediaCandidate, width: Int, height: Int, rotation: Int): Boolean =
            dimensionsMatch(expected.width, expected.height, width, height, rotation)

        fun dimensionsMatch(expected: PlayerMediaEvidence, width: Int, height: Int, rotation: Int): Boolean =
            dimensionsMatch(expected.width, expected.height, width, height, rotation)

        private fun dimensionsMatch(
            expectedWidth: Int, expectedHeight: Int, width: Int, height: Int, rotation: Int,
        ): Boolean {
            if (width !in 1..16384 || height !in 1..16384 ||
                expectedWidth !in 1..16384 || expectedHeight !in 1..16384) return false
            val target = expectedWidth.toDouble() / expectedHeight
            val actual = width.toDouble() / height
            fun near(ratio: Double) = ratio / target in 0.80..1.25
            return near(actual) || (rotation in setOf(90, 270) && near(1.0 / actual))
        }
        fun advertisementUrl(url: String): Boolean = runCatching {
            val uri=URI(url);val host=uri.host.orEmpty().lowercase();val path=uri.path.orEmpty().lowercase()
            val adDomain=listOf("doubleclick.net","googlesyndication.com","adnxs.com","adsterra.com","popads.net").any {host==it || host.endsWith(".$it")}
            val dimensions=Regex("(?:^|[/_.-])(\\d{2,4})[xX](\\d{2,4})(?=[/_. -]|$)").find(path)
            val banner=dimensions?.let {val w=it.groupValues[1].toInt();val h=it.groupValues[2].toInt();h>0 && w.toDouble()/h>4.0} ?: false
            val adLanding = Regex("(?:^|/)(?:pre)?landers?(?:/|$)").containsMatchIn(path) &&
                Regex("\\.(?:php|aspx|jsp|html?)$").containsMatchIn(path)
            adDomain || banner || adLanding || Regex("(?:^|/)(?:ads?|advert(?:isement)?s?|banners?|preroll)(?:/|[_.-]|$)").containsMatchIn(path)
        }.getOrDefault(true)
    }
}

/** Non-secret measurements retained in a download row after the original URLs are stripped. */
internal data class PlayerMediaEvidence(
    val frame: String,
    val duration: Double,
    val width: Int,
    val height: Int,
    val renderedWidth: Double,
    val renderedHeight: Double,
    val source: String,
    val userEngaged: Boolean,
) {
    fun eligible(): Boolean = frame.length in 1..100 && source in setOf("video", "hls") &&
        duration.isFinite() && duration > 0.0 &&
        width in 1..16384 && height in 1..16384 &&
        renderedWidth.isFinite() && renderedHeight.isFinite() &&
        confidence() != 0

    fun confidence(): Int {
        val aspect = width.toDouble() / height
        if (userEngaged && renderedWidth >= 80 && renderedHeight >= 64 &&
            width >= 64 && height >= 48 && aspect in 0.25..4.0) return 2
        if (duration >= 120 && width >= 160 && height >= 90 &&
            aspect in 0.45..3.2 && renderedWidth >= 200 && renderedHeight >= 110) return 1
        return 0
    }
}
