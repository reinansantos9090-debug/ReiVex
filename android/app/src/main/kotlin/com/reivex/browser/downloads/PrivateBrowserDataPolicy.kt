package com.reivex.browser.downloads

import java.util.UUID

internal object PrivateBrowserDataPolicy {
    const val PROFILE_PREFIX = "reivex-private-"

    fun isTemporaryProfile(name: String): Boolean {
        if (!name.startsWith(PROFILE_PREFIX)) return false
        val suffix = name.removePrefix(PROFILE_PREFIX)
        return runCatching { UUID.fromString(suffix).toString() == suffix }.getOrDefault(false)
    }

    fun allowFirstPartyCookies(verifiedProfileName: String, supportsCompletePurge: Boolean): Boolean =
        supportsCompletePurge && isTemporaryProfile(verifiedProfileName)
}
