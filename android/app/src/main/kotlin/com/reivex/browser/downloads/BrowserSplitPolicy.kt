package com.reivex.browser.downloads

import java.net.URI

/** A split is owned by exactly one live normal primary WebView. */
internal data class BrowserSplitSession(val profileId: String, val tabId: String, val primaryView: Any) {
    fun isCurrent(profileId: String, tabId: String, view: Any?, normalProfileAvailable: Boolean): Boolean =
        normalProfileAvailable && this.profileId == profileId && this.tabId == tabId && primaryView === view
}

internal data class BrowserSplitRequest(val session: BrowserSplitSession, val address: String)

internal object BrowserSplitPolicy {
    const val SIDE_BY_SIDE_DP = 700
    const val MAX_ADDRESS_LENGTH = 8_192

    data class Size(val width: Int, val height: Int)

    fun primarySize(width: Int, height: Int, breakpoint: Int, split: Boolean): Size = when {
        !split -> Size(width, height)
        width >= breakpoint -> Size(width / 2, height)
        else -> Size(width, height / 2)
    }

    fun address(input: String): String? {
        val value = input.trim()
        if (value.isEmpty()) return null
        return httpsAddress(if ("://" in value) value else "https://$value")
    }

    fun httpsAddress(value: String): String? {
        if (value.length !in 1..MAX_ADDRESS_LENGTH || value.any {
                it.isWhitespace() || it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt()
            }) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.port !in -1..65535 || uri.port == 0) return null
        // Normalize only the scheme. Preserve the encoded path, query and fragment.
        return "https:" + uri.toASCIIString().substringAfter(':')
    }

    fun permitsRequest(url: String, method: String, mainFrame: Boolean): Boolean =
        httpsAddress(url) != null && (!mainFrame || method.equals("GET", true))

    fun bindNamedProfile(expectedName: String?, supported: Boolean, bindVerified: (String) -> Boolean): Boolean =
        supported && !expectedName.isNullOrBlank() && bindVerified(expectedName)
}
