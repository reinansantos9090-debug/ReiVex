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

    fun dynamicColors(): Boolean = preferences.getBoolean(KEY_DYNAMIC_COLORS, false)
    fun setDynamicColors(enabled: Boolean) {
        preferences.edit().putBoolean(KEY_DYNAMIC_COLORS, enabled).apply()
    }

    // Reduced motion is now the fixed app-wide behavior, including existing installs.
    fun animationsDisabled(): Boolean = true
    fun setAnimationsDisabled(disabled: Boolean) {
        preferences.edit().putBoolean(KEY_REDUCE_MOTION, true).apply()
    }

    fun addListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = preferences.registerOnSharedPreferenceChangeListener(listener)
    fun removeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = preferences.unregisterOnSharedPreferenceChangeListener(listener)

    companion object {
        const val THEME_DARK = "dark"
        const val THEME_LIGHT = "light"
        const val THEME_SYSTEM = "system"
        private const val PREFERENCES = "reivex_appearance"
        private const val KEY_THEME = "theme_mode"
        const val KEY_DYNAMIC_COLORS = "dynamic_colors"
        private const val KEY_REDUCE_MOTION = "reduce_motion"
        private val THEMES = setOf(THEME_DARK, THEME_LIGHT, THEME_SYSTEM)
    }
}
