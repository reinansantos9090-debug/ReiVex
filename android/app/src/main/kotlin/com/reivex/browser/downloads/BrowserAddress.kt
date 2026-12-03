package com.reivex.browser.downloads

import java.net.URI
import java.net.URLEncoder

internal enum class BrowserSearchEngine(val id: String, val label: String, private val queryUrl: String) {
    GOOGLE("google", "Google", "https://www.google.com/search?q="),
    DUCKDUCKGO("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q="),
    BING("bing", "Bing", "https://www.bing.com/search?q=");

    fun search(query: String): String = queryUrl + URLEncoder.encode(query, "UTF-8")

    companion object {
        fun fromId(id: String?): BrowserSearchEngine = entries.firstOrNull { it.id == id } ?: GOOGLE
    }
}

internal fun validatedBrowserPage(url: String): String? {
    val parsed = runCatching { URI(url) }.getOrNull() ?: return null
    return parsed.takeIf {
        it.scheme?.lowercase() in setOf("http", "https") && it.host != null &&
            it.rawUserInfo == null && it.port <= 65535
    }?.toASCIIString()
}

/** URL-only, memory-only recovery. Never retains WebViews, form state, or request headers. */
internal class RecentlyClosedBrowserPages(private val capacity: Int = 10) {
    init { require(capacity > 0) }
    private val pages = ArrayDeque<String>()
    val isNotEmpty: Boolean get() = pages.isNotEmpty()

    fun record(url: String) {
        val page = validatedBrowserPage(url) ?: return
        pages.remove(page)
        pages.addLast(page)
        if (pages.size > capacity) pages.removeFirst()
    }

    fun takeLatest(): String? = pages.removeLastOrNull()
}

/**
 * Address-bar input is not automatically a hostname. Bare words and phrases
 * are searches; only real web hosts are promoted to URLs.
 */
internal object BrowserAddress {
    private val domain=Regex("(?i)^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
    private val ipv4=Regex("^(?:[0-9]{1,3}\\.){3}[0-9]{1,3}$")
    private val forbidden=Regex("(?i)^(?:javascript|data|file|content|intent|about):")
    private fun isHost(host:String):Boolean =
        host.equals("localhost",true) || host.matches(domain) ||
            (host.matches(ipv4) && host.split('.').all {it.toInt() in 0..255}) ||
            host.contains(':')

    fun resolve(text:String, engine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE):String? {
        val raw=text.trim()
        if(raw.isBlank() || raw.any {it.isISOControl()} || forbidden.containsMatchIn(raw))return null
        val explicit=raw.startsWith("https://",true) || raw.startsWith("http://",true)
        if(raw.contains("://") && !explicit)return null
        if(raw.any {it.isWhitespace()})return engine.search(raw)

        val prefix=if(explicit)raw.substringAfter("://") else raw
        val authority=prefix.substringBefore('/').substringBefore('?').substringBefore('#')
        val host=authority.substringBeforeLast('@').let {if('@' in authority)"" else it}
            .let {if(it.startsWith("["))it.substringBefore(']')+"]" else it.substringBefore(':')}
        if(host.isEmpty())return null
        val hostname=host.removePrefix("[").removeSuffix("]")
        if(!isHost(hostname))return engine.search(prefix.trimEnd('/'))

        val scheme=if(!explicit && (hostname.equals("localhost",true) || hostname=="127.0.0.1")) "http://"
            else "https://"
        val candidate=if(explicit)raw else scheme+raw
        return validatedBrowserPage(candidate)
    }
}

internal object BrowserPrivacyPolicy {
    fun privateAddress(input: String, engine: BrowserSearchEngine): String? {
        val raw = input.trim()
        val page = if (raw.contains("://")) validatedBrowserPage(raw) else BrowserAddress.resolve(raw, engine)
        return page?.takeIf { secureOrigin(it) != null }
    }

    fun secureOrigin(url: String): String? {
        val parsed = validatedBrowserPage(url)?.let(::URI) ?: return null
        if (!parsed.scheme.equals("https", true)) return null
        val host = parsed.host.lowercase(java.util.Locale.ROOT)
        return "https://" + host + if (parsed.port == -1 || parsed.port == 443) "" else ":${parsed.port}"
    }

    fun restorableAddress(url: String, hasExternalHeaders: Boolean): String? {
        if (hasExternalHeaders) return null
        val clean = validatedBrowserPage(url) ?: return null
        val parsed = URI(clean)
        return clean.takeIf { parsed.rawQuery == null && parsed.rawFragment == null }
    }
}
