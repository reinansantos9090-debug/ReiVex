package com.reivex.browser.downloads

import java.net.URI

/** No history, credential store, raw page addresses or private-profile data enter the index. */
internal object BrowserSiteManagerPolicy {
    fun addressOrigin(address: String): String? {
        val origin = BrowserPrivacyPolicy.secureOrigin(address.trim()) ?: return null
        return origin.takeIf { it.length <= 300 && (URI(it).port == -1 || URI(it).port in 1..65535) }
    }

    private fun canonical(origin: String): Boolean = addressOrigin(origin) == origin

    fun savedOrigins(display: Set<String>, text: Set<String>, vararg exactOrigins: Set<String>): List<String> =
        buildSet {
            BrowserSitePreferences.canonicalize(display).forEach { add(it.substringBefore('|')) }
            BrowserSitePreferences.canonicalizeTextScales(text).forEach { add(it.substringBefore('|')) }
            exactOrigins.forEach { entries -> entries.filterTo(this, ::canonical) }
        }.filter(::canonical).sorted()

    data class Scope(val profileId: String, val tabId: String) {
        fun canEdit(activeProfile: String, activeTab: String, storedProfile: String?, available: Boolean, privateMode: Boolean) =
            available && !privateMode && profileId == activeProfile && profileId == storedProfile && tabId == activeTab
    }

    /** Review/revoke stored grants anywhere; adding a grant still requires the loaded HTTPS origin. */
    fun mayChangeException(origin: String, enabled: Boolean, loadedOrigin: String?): Boolean =
        canonical(origin) && (!enabled || origin == loadedOrigin)
}
