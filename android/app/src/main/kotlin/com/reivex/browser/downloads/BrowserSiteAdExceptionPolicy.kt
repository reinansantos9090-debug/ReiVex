package com.reivex.browser.downloads

import io.github.edsuns.adblockclient.ResourceType

/** Exact HTTPS-origin exceptions for ordinary subresource filtering in one normal profile. */
internal object BrowserSiteAdExceptionPolicy {
    const val PREF = "browser_ad_filter_exceptions_v1"
    const val MAX_ORIGINS = 100

    fun canonicalize(origins: Set<String>): Set<String> = origins.asSequence()
        .mapNotNull { raw ->
            BrowserPrivacyPolicy.secureOrigin(raw)?.takeIf { it == raw }
        }
        .distinct()
        .sorted()
        .take(MAX_ORIGINS)
        .toCollection(linkedSetOf())

    fun change(origins: Set<String>, urlOrOrigin: String, enabled: Boolean): Set<String> {
        val clean = canonicalize(origins)
        val origin = BrowserPrivacyPolicy.secureOrigin(urlOrOrigin) ?: return clean
        if (!enabled) return clean - origin
        if (origin in clean || clean.size >= MAX_ORIGINS) return clean
        return (clean + origin).toSortedSet()
    }

    // No metadata means no exception: WebView does not expose the initiating frame reliably.
    fun isKnownSubresourceDestination(destination: String?): Boolean = when (destination) {
        "script", "style", "image", "font", "video", "audio" -> true
        else -> false
    }

    fun bypassesNetworkFilter(
        profileId: String?,
        privateMode: Boolean,
        pageUrl: String,
        resourceType: ResourceType,
        exceptionsByProfile: Map<String, Set<String>>,
        initiatorUrl: String? = pageUrl,
    ): Boolean {
        if (privateMode || profileId.isNullOrBlank() || initiatorUrl == null) return false
        val exceptions = exceptionsByProfile[profileId]?.takeUnless(Set<String>::isEmpty) ?: return false
        when (resourceType) {
            ResourceType.CSS, ResourceType.SCRIPT, ResourceType.IMAGE,
            ResourceType.FONT, ResourceType.MEDIA -> Unit
            else -> return false
        }
        val origin = BrowserPrivacyPolicy.secureOrigin(pageUrl) ?: return false
        if (origin !in exceptions) return false
        return BrowserPrivacyPolicy.secureOrigin(initiatorUrl) == origin
    }
}
