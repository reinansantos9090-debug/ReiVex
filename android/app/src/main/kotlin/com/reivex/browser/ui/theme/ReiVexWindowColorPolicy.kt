package com.reivex.browser.ui.theme

/** Resolve the app preference consistently for Compose and native Activity windows. */
internal fun resolveReiVexDarkTheme(themeMode: String?, systemDark: Boolean): Boolean =
    when (themeMode?.trim()?.lowercase()) {
        "light" -> false
        "system" -> systemDark
        else -> true
    }

/** Matches the opaque canvases used by the app's light and AMOLED palettes. */
internal fun resolveReiVexWindowBackgroundColor(themeMode: String?, systemDark: Boolean): Int =
    if (resolveReiVexDarkTheme(themeMode, systemDark)) 0xFF000000.toInt() else 0xFFF7F7F7.toInt()
