package com.reivex.browser.downloads

import android.content.Context
import android.content.SharedPreferences
import com.reivex.browser.profiles.DEFAULT_BROWSER_PROFILE_ID
import com.reivex.browser.profiles.isProfileId
import java.util.concurrent.atomic.AtomicBoolean

/** The identifier is a display/compatibility preference, never a transfer header. */
internal object BrowserCustomUserAgent {
    const val PREF = "browser.user_agent_override"
    const val MAX_LENGTH = 512

    // Service Workers outlive an Activity and provide no renderer identity.
    // Do not retain old custom strings just to find them in late callbacks.
    private val serviceWorkerMayCarryOverride = AtomicBoolean(false)

    fun noteRendererOverride() = serviceWorkerMayCarryOverride.set(true)

    fun acceptsServiceWorkerHeader(name: String): Boolean =
        !name.equals("User-Agent", ignoreCase = true) || !serviceWorkerMayCarryOverride.get()

    fun validate(value: String?): String? =
        value?.takeIf { it.length in 1..MAX_LENGTH && it.all { char -> char in ' '..'~' } }
            ?.trim()?.takeIf { it.isNotEmpty() }

    fun sessionPreferences(context: Context, profileId: String): SharedPreferences? {
        val name = when {
            profileId == DEFAULT_BROWSER_PROFILE_ID -> BROWSER_NAVIGATION_PREFS
            isProfileId(profileId) -> "reivex.browser_profile_session.$profileId"
            else -> return null
        }
        return context.getSharedPreferences(name, Context.MODE_PRIVATE)
    }

    fun read(preferences: SharedPreferences?): String? =
        validate(runCatching { preferences?.getString(PREF, null) }.getOrNull())

    /** Returns false instead of replacing a stored value when the new candidate is invalid. */
    fun save(preferences: SharedPreferences, value: String?): Boolean {
        val clean = if (value == null) null else validate(value) ?: return false
        val edit = preferences.edit()
        if (clean == null) edit.remove(PREF) else edit.putString(PREF, clean)
        edit.apply()
        return true
    }
}

/**
 * WebView and Service Worker callbacks can outlive a change of preference. After an
 * override was applied to a renderer, never use any subsequent observed UA from it
 * for a transfer; use the existing built-in desktop/mobile value instead.
 */
internal class BrowserUserAgentBoundary(
    private val onCustomized: () -> Unit = BrowserCustomUserAgent::noteRendererOverride,
) {
    private val wasCustomized = AtomicBoolean(false)

    fun forNavigation(builtIn: String, custom: String?): String {
        val override = BrowserCustomUserAgent.validate(custom) ?: return builtIn
        if (!wasCustomized.getAndSet(true)) onCustomized()
        return override
    }

    fun forTransfer(reported: String?, builtIn: String): String? =
        if (wasCustomized.get()) builtIn else reported

    fun acceptsObservedHeader(name: String): Boolean =
        !name.equals("User-Agent", ignoreCase = true) || !wasCustomized.get()
}
