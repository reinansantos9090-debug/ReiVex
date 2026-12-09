package com.reivex.browser.ui.theme

/** Resolve the app preference consistently for Compose and native Activity windows. */
internal fun resolveReiVexDarkTheme(themeMode: String?, systemDark: Boolean): Boolean =
    when (themeMode?.trim()?.lowercase()) {
        "light" -> false
        "system" -> systemDark
        else -> true
    }

/** Fallback canvas for native windows when Android wallpaper tones are unavailable. */
internal fun resolveReiVexWindowBackgroundColor(themeMode: String?, systemDark: Boolean): Int =
    if (resolveReiVexDarkTheme(themeMode, systemDark)) TONAL_DARK_BACKGROUND else TONAL_LIGHT_BACKGROUND
