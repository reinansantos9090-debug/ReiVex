package com.reivex.browser.downloads

internal data class BrowserSiteControlRules(
    val blockJavaScript: Boolean = false,
    val blockImages: Boolean = false,
    val blockThirdPartyCookies: Boolean = false,
)

internal data class BrowserSiteControlPreferences(
    val javaScriptOrigins: Set<String> = emptySet(),
    val imageOrigins: Set<String> = emptySet(),
    val thirdPartyCookieOrigins: Set<String> = emptySet(),
) {
    fun forOrigin(url: String): BrowserSiteControlRules {
        val origin = BrowserPrivacyPolicy.secureOrigin(url) ?: return BrowserSiteControlRules()
        return BrowserSiteControlRules(
            blockJavaScript = origin in javaScriptOrigins,
            blockImages = BrowserSitePreferences.imagesDisabled(imageOrigins, origin),
            blockThirdPartyCookies = origin in thirdPartyCookieOrigins,
        )
    }

    /** Returns null if the origin is invalid or any new rule would exceed its storage limit. */
    fun set(url: String, rules: BrowserSiteControlRules): BrowserSiteControlPreferences? {
        val origin = BrowserPrivacyPolicy.secureOrigin(url) ?: return null
        val updated = copy(
            javaScriptOrigins = BrowserSitePreferences.setRestrictedOrigin(
                javaScriptOrigins, origin, rules.blockJavaScript,
            ),
            imageOrigins = BrowserSitePreferences.setImagesDisabled(imageOrigins, origin, rules.blockImages),
            thirdPartyCookieOrigins = BrowserSitePreferences.setRestrictedOrigin(
                thirdPartyCookieOrigins, origin, rules.blockThirdPartyCookies,
            ),
        )
        return updated.takeIf { it.forOrigin(origin) == rules }
    }
}

/** Own one instance per normal browsing WebView. Call only on the UI thread. */
internal class BrowserSiteControlPolicy {
    private var siteRestrictions = BrowserSiteControlRules()

    /**
     * Evaluate before an app load or reload. Main-frame callbacks may also use this to tighten
     * settings for an observed destination. They cannot retroactively block work already started.
     */
    fun forMainFrame(
        url: String,
        normalProfile: Boolean,
        preferences: BrowserSiteControlPreferences,
        profileBlocksThirdPartyCookies: Boolean,
    ): BrowserSiteControlRules? {
        if (!normalProfile) return null
        val requested = preferences.forOrigin(url)
        // A WebView setting also affects the outgoing document. Keep restrictions for the life
        // of that view so a redirect, form submission or history entry cannot relax them.
        siteRestrictions = BrowserSiteControlRules(
            blockJavaScript = siteRestrictions.blockJavaScript || requested.blockJavaScript,
            blockImages = siteRestrictions.blockImages || requested.blockImages,
            blockThirdPartyCookies = siteRestrictions.blockThirdPartyCookies || requested.blockThirdPartyCookies,
        )
        return siteRestrictions.copy(
            blockThirdPartyCookies = !acceptsThirdPartyCookies(profileBlocksThirdPartyCookies),
        )
    }

    fun forWebViewRequest(
        url: String,
        isMainFrame: Boolean,
        method: String,
        normalProfile: Boolean,
        preferences: BrowserSiteControlPreferences,
        profileBlocksThirdPartyCookies: Boolean,
    ): BrowserSiteControlRules? =
        if (isMainFrame && method == "GET") {
            forMainFrame(url, normalProfile, preferences, profileBlocksThirdPartyCookies)
        } else {
            null
        }

    /** Use this for a user's change to the profile-wide setting in the normal browser. */
    fun popupCookieAcceptance(profileBlocksThirdPartyCookies: Boolean, namedProfile: Boolean): Boolean? =
        BrowserThirdPartyCookies.popupAcceptance(!acceptsThirdPartyCookies(profileBlocksThirdPartyCookies), namedProfile)

    fun acceptsThirdPartyCookies(profileBlocksThirdPartyCookies: Boolean): Boolean =
        BrowserThirdPartyCookies.pageAcceptance(profileBlocksThirdPartyCookies || siteRestrictions.blockThirdPartyCookies)
}
