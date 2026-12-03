package com.reivex.browser.downloads

import java.net.URI

internal object BrowserNavigationUxPolicy {
    private val chromeVersion = Regex("""(?:^|\s)Chrome/([0-9]+(?:\.[0-9]+){1,3})(?:\s|$)""")

    fun homePage(input: String): String? {
        val candidate = input.trim().takeIf { it.length in 1..2048 } ?: return null
        val url = validatedBrowserPage(candidate) ?: return null
        val parsed = URI(url)
        return url.takeIf { parsed.scheme.equals("https", true) && parsed.rawQuery == null && parsed.rawFragment == null }
    }

    fun linkTarget(url: String?): String? = url?.takeIf { it.length in 1..8192 }?.let(::validatedBrowserPage)

    fun mobileUserAgent(base: String): String = base.replace("; wv", "").replace("Version/4.0 ", "")

    fun desktopUserAgent(base: String): String? = chromeVersion.find(base)?.groupValues?.get(1)?.let { version ->
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version Safari/537.36"
    }
}

internal const val BROWSER_NAVIGATION_PREFS = "reivex.browser_navigation"
internal const val BROWSER_DESKTOP_DEFAULT = "prefer_desktop"
internal const val BROWSER_TEXT_SCALE = "web_text_scale"

internal fun browserTextScale(raw: String?): Int =
    raw?.toIntOrNull()?.takeIf { it in listOf(100,115,130,150) } ?: 100

internal data class BrowserNormalTabState(val address: String, val desktop: Boolean)

internal fun restoreNormalBrowserTabs(addresses: List<String>, flags: String?): List<BrowserNormalTabState> {
    val bounded = addresses.take(24)
    val matchedFlags = flags?.takeIf { it.length == bounded.size && it.all { f -> f == '0' || f == '1' } }
    return bounded.mapIndexed { index, address ->
        BrowserNormalTabState(BrowserPrivacyPolicy.restorableAddress(address, false).orEmpty(),
            matchedFlags?.get(index) == '1')
    }
}

internal fun encodeDesktopFlags(tabs: List<BrowserNormalTabState>): String =
    tabs.take(24).joinToString("") { if (it.desktop) "1" else "0" }
