package com.reivex.browser.downloads

import java.net.URI

internal object BrowserLocationPolicy {
    fun trustedOrigin(requestOrigin: String, committedOrigin: String?, topUrl: String, foreground: Boolean): String? {
        if (!foreground || committedOrigin == null) return null
        val request = runCatching { URI(requestOrigin) }.getOrNull() ?: return null
        if (!request.rawPath.isNullOrEmpty() && request.rawPath != "/") return null
        if (request.rawQuery != null || request.rawFragment != null) return null
        val origin = BrowserPrivacyPolicy.secureOrigin(requestOrigin) ?: return null
        return origin.takeIf { it == committedOrigin && it == BrowserPrivacyPolicy.secureOrigin(topUrl) }
    }

    fun canGrant(origin: String, navigation: Long, currentOrigin: String?, currentNavigation: Long, foreground: Boolean): Boolean =
        foreground && origin == currentOrigin && navigation == currentNavigation
}
