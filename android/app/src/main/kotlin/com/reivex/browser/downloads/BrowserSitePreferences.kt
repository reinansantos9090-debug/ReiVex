package com.reivex.browser.downloads

/** A site can inherit the profile default or explicitly request one display mode. */
internal enum class BrowserSiteDisplayMode {
    PROFILE_DEFAULT,
    MOBILE,
    DESKTOP,
}

/** Exact-HTTPS-origin persistence for normal browser profile display preferences. */
internal object BrowserSitePreferences {
    const val PREF = "browser_site_display_modes_v1"
    const val JAVASCRIPT_BLOCK_PREF = "browser_site_javascript_block_origins_v1"
    const val THIRD_PARTY_COOKIE_BLOCK_PREF = "browser_site_third_party_cookie_block_origins_v1"
    const val IMAGE_PREF = "browser_site_image_modes_v1"
    const val TEXT_SCALE_PREF = "browser_site_text_scales_v1"
    const val MAX_SITES = 100

    fun textScaleForOrigin(entries: Set<String>, urlOrOrigin: String, profileScale: Int): Int =
        explicitTextScale(entries, urlOrOrigin) ?: profileScale

    fun explicitTextScale(entries: Set<String>, urlOrOrigin: String): Int? {
        val origin = BrowserPrivacyPolicy.secureOrigin(urlOrOrigin) ?: return null
        val prefix = "$origin|"
        return entries.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
            ?.toIntOrNull()?.takeIf { it in BROWSER_TEXT_SCALE_CHOICES }
    }

    fun setTextScale(entries: Set<String>, urlOrOrigin: String, scale: Int?): Set<String> {
        val origin = BrowserPrivacyPolicy.secureOrigin(urlOrOrigin) ?: return canonicalizeTextScales(entries)
        val values = decodeTextScales(entries).toMutableMap()
        if (scale != null && scale !in BROWSER_TEXT_SCALE_CHOICES) return encodeTextScales(values)
        if (scale == null) values.remove(origin) else {
            if (origin !in values && values.size >= MAX_SITES) return encodeTextScales(values)
            values[origin] = scale
        }
        return encodeTextScales(values)
    }

    fun canonicalizeTextScales(entries: Set<String>): Set<String> = encodeTextScales(decodeTextScales(entries))

    private fun decodeTextScales(entries: Set<String>): Map<String, Int> {
        val result = linkedMapOf<String, Int>()
        entries.asSequence().sorted().forEach { record ->
            val fields = record.split('|')
            if (fields.size != 2) return@forEach
            val origin = BrowserPrivacyPolicy.secureOrigin(fields[0])?.takeIf { it == fields[0] } ?: return@forEach
            val scale = fields[1].toIntOrNull()?.takeIf { it in BROWSER_TEXT_SCALE_CHOICES } ?: return@forEach
            result[origin] = scale
            if (result.size >= MAX_SITES) return result
        }
        return result
    }

    private fun encodeTextScales(values: Map<String, Int>): Set<String> =
        values.toSortedMap().entries.take(MAX_SITES).mapTo(linkedSetOf()) { (origin, scale) -> "$origin|$scale" }

    fun forOrigin(entries: Set<String>, urlOrOrigin: String): BrowserSiteDisplayMode {
        val origin = BrowserPrivacyPolicy.secureOrigin(urlOrOrigin) ?: return BrowserSiteDisplayMode.PROFILE_DEFAULT
        return decode(entries)[origin] ?: BrowserSiteDisplayMode.PROFILE_DEFAULT
    }

    fun set(
        entries: Set<String>,
        urlOrOrigin: String,
        mode: BrowserSiteDisplayMode,
    ): Set<String> {
        val origin = BrowserPrivacyPolicy.secureOrigin(urlOrOrigin) ?: return canonicalize(entries)
        val preferences = decode(entries).toMutableMap()
        if (mode == BrowserSiteDisplayMode.PROFILE_DEFAULT) {
            preferences.remove(origin)
        } else {
            if (origin !in preferences && preferences.size >= MAX_SITES) return encode(preferences)
            preferences[origin] = mode
        }
        return encode(preferences)
    }

    fun resolve(
        mode: BrowserSiteDisplayMode,
        profileDefaultDesktop: Boolean,
        tabOverride: Boolean? = null,
    ): Boolean = tabOverride ?: when (mode) {
        BrowserSiteDisplayMode.PROFILE_DEFAULT -> profileDefaultDesktop
        BrowserSiteDisplayMode.MOBILE -> false
        BrowserSiteDisplayMode.DESKTOP -> true
    }

    fun imagesDisabled(entries: Set<String>, urlOrOrigin: String): Boolean {
        val origin = BrowserPrivacyPolicy.secureOrigin(urlOrOrigin) ?: return false
        return origin in entries
    }

    fun setImagesDisabled(entries: Set<String>, urlOrOrigin: String, disabled: Boolean): Set<String> =
        setRestrictedOrigin(entries, urlOrOrigin, disabled)

    fun canonicalizeImageOrigins(entries: Set<String>): Set<String> = canonicalizeRestrictedOrigins(entries)

    fun setRestrictedOrigin(entries: Set<String>, urlOrOrigin: String, restricted: Boolean): Set<String> {
        val origin = BrowserPrivacyPolicy.secureOrigin(urlOrOrigin) ?: return canonicalizeRestrictedOrigins(entries)
        val values = canonicalizeRestrictedOrigins(entries).toMutableSet()
        if (restricted) {
            if (origin !in values && values.size >= MAX_SITES) return values
            values.add(origin)
        } else values.remove(origin)
        return values.toSortedSet()
    }

    fun canonicalizeRestrictedOrigins(entries: Set<String>): Set<String> = entries.asSequence()
        .sorted()
        .filter { BrowserPrivacyPolicy.secureOrigin(it) == it }
        .take(MAX_SITES)
        .toSet()

    fun canonicalize(entries: Set<String>): Set<String> = encode(decode(entries))

    private fun decode(entries: Set<String>): Map<String, BrowserSiteDisplayMode> {
        val result = linkedMapOf<String, BrowserSiteDisplayMode>()
        entries.asSequence().sorted().forEach { record ->
            val fields = record.split('|')
            if (fields.size != 2) return@forEach
            val origin = BrowserPrivacyPolicy.secureOrigin(fields[0])
                ?.takeIf { it == fields[0] } ?: return@forEach
            val mode = when (fields[1]) {
                "M" -> BrowserSiteDisplayMode.MOBILE
                "D" -> BrowserSiteDisplayMode.DESKTOP
                else -> return@forEach
            }
            result[origin] = mode
            if (result.size >= MAX_SITES) return result
        }
        return result
    }

    private fun encode(preferences: Map<String, BrowserSiteDisplayMode>): Set<String> =
        preferences.toSortedMap().entries.take(MAX_SITES).mapTo(linkedSetOf()) { (origin, mode) ->
            "$origin|${if (mode == BrowserSiteDisplayMode.MOBILE) "M" else "D"}"
        }
}
