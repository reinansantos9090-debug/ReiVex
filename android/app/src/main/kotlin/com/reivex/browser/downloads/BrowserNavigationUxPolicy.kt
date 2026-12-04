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

    fun closedNormalTabTarget(
        committedAddress: String?,
        homeAddress: String?,
        hasExternalHeaders: Boolean,
        desktop: Boolean,
    ): BrowserNormalTabState? {
        val address = committedAddress?.takeIf { it.length in 1..8192 }
            ?.let { BrowserPrivacyPolicy.restorableAddress(it, hasExternalHeaders) } ?: return null
        val parsed = URI(address)
        // Path parameters can carry URL-rewritten session credentials.
        if (';' in parsed.path) return null
        val page = parsed.normalize()
        // WebView can append a slash or canonicalize the case/default port of the home URL.
        val home = homeAddress?.let(::homePage)?.let { URI(it).normalize() }
        if (home != null && page.scheme.equals(home.scheme, true) && page.host.equals(home.host, true) &&
            (page.port.takeIf { it != -1 } ?: 443) == (home.port.takeIf { it != -1 } ?: 443) &&
            page.path.ifEmpty { "/" } == home.path.ifEmpty { "/" }) return null

        val path = page.path
        val extension = DownloadFileKind.extension(path)
        if (DownloadSourceSelection.kind(address) != DownloadSourceSelection.Kind.PAGE_OR_GATEWAY ||
            extension in setOf("meta4", "metalink") ||
            (extension !in setOf("html", "htm") && DownloadFileKind.isOrdinaryFileName(path))) return null
        return BrowserNormalTabState(address, desktop)
    }

    fun mobileUserAgent(base: String): String = base.replace("; wv", "").replace("Version/4.0 ", "")

    fun desktopUserAgent(base: String): String? = chromeVersion.find(base)?.groupValues?.get(1)?.let { version ->
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$version Safari/537.36"
    }
}

internal const val BROWSER_NAVIGATION_PREFS = "reivex.browser_navigation"
internal const val BROWSER_DESKTOP_DEFAULT = "prefer_desktop"
internal const val BROWSER_TEXT_SCALE = "web_text_scale"
internal const val MAX_NORMAL_BROWSER_TABS = 24

internal fun browserTextScale(raw: String?): Int =
    raw?.toIntOrNull()?.takeIf { it in listOf(100,115,130,150) } ?: 100

internal data class BrowserNormalTabState(val address: String, val desktop: Boolean)

/** Owned by one Activity instance. Entries contain only a validated address and display mode. */
internal class ClosedNormalBrowserTabs {
    private val entries = ArrayDeque<BrowserNormalTabState>()
    val hasEntries: Boolean get() = entries.isNotEmpty()

    fun record(committedAddress: String?, homeAddress: String?, hasExternalHeaders: Boolean, desktop: Boolean) {
        val target = BrowserNavigationUxPolicy.closedNormalTabTarget(
            committedAddress, homeAddress, hasExternalHeaders, desktop,
        ) ?: return
        entries.addLast(target)
        if (entries.size > 5) entries.removeFirst()
    }

    fun reopen(privateSession: Boolean, open: (BrowserNormalTabState) -> Boolean) {
        if (privateSession) return
        val target = entries.lastOrNull() ?: return
        if (open(target)) entries.removeLast()
    }
}

internal fun restoreNormalBrowserTabs(addresses: List<String>, flags: String?): List<BrowserNormalTabState> {
    val bounded = addresses.take(MAX_NORMAL_BROWSER_TABS)
    val matchedFlags = flags?.takeIf { it.length == bounded.size && it.all { f -> f == '0' || f == '1' } }
    return bounded.mapIndexed { index, address ->
        BrowserNormalTabState(BrowserPrivacyPolicy.restorableAddress(address, false).orEmpty(),
            matchedFlags?.get(index) == '1')
    }
}

internal fun encodeDesktopFlags(tabs: List<BrowserNormalTabState>): String =
    tabs.take(MAX_NORMAL_BROWSER_TABS).joinToString("") { if (it.desktop) "1" else "0" }
