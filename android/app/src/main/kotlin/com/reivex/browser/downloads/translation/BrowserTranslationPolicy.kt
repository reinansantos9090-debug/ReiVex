package com.reivex.browser.downloads.translation

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.SecureRandom
import java.util.Locale

internal data class BrowserTranslationRequest(
    val tabId: String,
    val profileId: String,
    val pageUrl: String,
    val pageEpoch: Int,
)

internal data class BrowserTranslationNode(val id: String, val text: String)

internal data class BrowserTranslationSnapshot(
    val token: String,
    val nodes: List<BrowserTranslationNode>,
    val language: String = "",
    val bounded: Boolean = false,
)

/** Bounded, in-memory policy for one user-requested translation of the active loaded page. */
internal object BrowserTranslationPolicy {
    const val MAX_NODES = 200
    const val MAX_NODE_CHARS = 1_200
    const val MAX_TOTAL_CHARS = 24_000

    private val tokenPattern = Regex("[0-9a-f]{32}")
    private val nodeIdPattern = Regex("n[0-9]{1,3}")

    fun newToken(random: SecureRandom = SecureRandom()): String =
        ByteArray(16).also(random::nextBytes)
            .joinToString("") { byte -> "%02x".format(byte) }

    fun isValidToken(token: String): Boolean = tokenPattern.matches(token)

    fun isEligibleUrl(url: String): Boolean = runCatching {
        val uri = URI(url)
        uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") &&
            !uri.host.isNullOrBlank() &&
            uri.userInfo == null
    }.getOrDefault(false)

    fun isCurrent(
        request: BrowserTranslationRequest,
        tabId: String,
        profileId: String,
        pageUrl: String,
        pageEpoch: Int,
        activeWebView: Boolean,
        privateMode: Boolean,
        pageLoading: Boolean,
    ): Boolean =
        !privateMode && !pageLoading && activeWebView &&
            request.tabId == tabId &&
            request.profileId == profileId &&
            request.pageUrl == pageUrl &&
            request.pageEpoch == pageEpoch &&
            isEligibleUrl(pageUrl)

    /** WebView's evaluateJavascript callback wraps this JSON payload in a JSON string. */
    fun decodeSnapshot(raw: String?, expectedToken: String): BrowserTranslationSnapshot? =
        runCatching {
            if (!isValidToken(expectedToken) || raw.isNullOrBlank() ||
                raw == "null" || raw.length > 330_000
            ) return null

            val payload = JSONArray("[$raw]").optString(0)
            if (payload.isBlank() || payload == "null") return null

            val json = JSONObject(payload)
            if (json.optString("token") != expectedToken) return null
            val source = json.optJSONArray("nodes") ?: return null

            val nodes = ArrayList<BrowserTranslationNode>(
                minOf(source.length(), MAX_NODES),
            )
            val ids = HashSet<String>()
            var totalChars = 0

            for (index in 0 until minOf(source.length(), MAX_NODES)) {
                val item = source.optJSONObject(index) ?: continue
                val id = item.optString("id")
                val text = item.optString("text")
                if (!nodeIdPattern.matches(id) || !ids.add(id) ||
                    text.isBlank() || text.length > MAX_NODE_CHARS
                ) continue
                if (text.length > MAX_TOTAL_CHARS - totalChars) break

                nodes += BrowserTranslationNode(id, text)
                totalChars += text.length
            }
            if (nodes.isEmpty()) null
            else BrowserTranslationSnapshot(
                expectedToken, nodes,
                json.optString("language").takeIf { it.length <= 35 && it.matches(Regex("[a-zA-Z0-9-]+")) }.orEmpty(),
                json.optBoolean("bounded"),
            )
        }.getOrNull()

    /** JSON-encode all arguments. Page text is never interpolated into executable source. */
    fun applyScript(token: String, translations: Map<String, String>): String? {
        if (!isValidToken(token)) return null

        val safeValues = JSONObject()
        translations.forEach { (id, text) ->
            if (nodeIdPattern.matches(id) &&
                text.isNotBlank() &&
                text.length <= MAX_NODE_CHARS
            ) safeValues.put(id, text)
        }

        val slot = JSONObject.quote("__rvx_translation_$token")
        return "(window[$slot] && window[$slot].apply($safeValues));"
    }

    fun undoScript(token: String): String? {
        if (!isValidToken(token)) return null
        val slot = JSONObject.quote("__rvx_translation_$token")
        return "(window[$slot] && window[$slot].undo());"
    }
}
