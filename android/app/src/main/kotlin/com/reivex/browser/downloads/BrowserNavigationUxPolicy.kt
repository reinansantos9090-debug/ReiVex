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
