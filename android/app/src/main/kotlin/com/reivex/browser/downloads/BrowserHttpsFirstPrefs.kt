package com.reivex.browser.downloads

import android.content.SharedPreferences

/** Construída com profileSessionPreferences do perfil normal selecionado. */
internal class BrowserHttpsFirstPrefs(
    private val preferences: SharedPreferences,
) {
    var enabled: Boolean
        get() = runCatching {
            preferences.getBoolean(KEY_ENABLED, false)
        }.getOrDefault(false)
        set(value) {
            preferences.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    private companion object {
        const val KEY_ENABLED = "browser_https_first_enabled"
    }
}
