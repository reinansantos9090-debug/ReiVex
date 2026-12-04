package com.reivex.browser.ui.preferences

import android.content.Context
import android.content.SharedPreferences

/** Small, app-wide appearance settings store. Values are intentionally independent of module data. */
internal class ReiVexAppearancePreferences(context: Context) {
    private val preferences: SharedPreferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun themeMode(): String = preferences.getString(KEY_THEME, THEME_DARK).orEmpty().takeIf { it in THEMES } ?: THEME_DARK
    fun setThemeMode(mode: String) {
        require(mode in THEMES) { "Unsupported ReiVex theme mode" }
        preferences.edit().putString(KEY_THEME, mode).apply()
    }

    fun animationsDisabled(): Boolean = preferences.getBoolean(KEY_REDUCE_MOTION, false)
    fun setAnimationsDisabled(disabled: Boolean) {
        preferences.edit().putBoolean(KEY_REDUCE_MOTION, disabled).apply()
    }

    fun addListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = preferences.registerOnSharedPreferenceChangeListener(listener)
    fun removeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = preferences.unregisterOnSharedPreferenceChangeListener(listener)

    companion object {
        const val THEME_DARK = "dark"
        const val THEME_LIGHT = "light"
        const val THEME_SYSTEM = "system"
        private const val PREFERENCES = "reivex_appearance"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_REDUCE_MOTION = "reduce_motion"
        private val THEMES = setOf(THEME_DARK, THEME_LIGHT, THEME_SYSTEM)
    }
}
