package com.reivex.browser.downloads

internal object BrowserDetectionRules {
    const val PREF = "smart_detection_disabled_origins"
    const val LIMIT = 100

    fun clean(values: Set<String>): Set<String> =
        values.asSequence().filter { it.length <= 300 && BrowserPrivacyPolicy.secureOrigin(it) == it }
            .sorted().take(LIMIT).toSet()

    fun enabled(url: String?, disabled: Set<String>): Boolean =
        url != null && BrowserPrivacyPolicy.secureOrigin(url) !in disabled

    fun change(disabled: Set<String>, site: String, enabled: Boolean): Set<String> {
        val origin = BrowserPrivacyPolicy.secureOrigin(site) ?: return disabled
        if (enabled) return disabled - origin
        if (disabled.size >= LIMIT && origin !in disabled) return disabled
        return disabled + origin
    }
}
