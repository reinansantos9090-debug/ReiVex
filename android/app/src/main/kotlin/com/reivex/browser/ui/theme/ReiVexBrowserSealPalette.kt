package com.reivex.browser.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Browser color roles from revision e7ab6b7, separate from the newer app palette.
private const val BROWSER_SEAL_DARK_BACKGROUND = 0xFF111A10.toInt()
private const val BROWSER_SEAL_LIGHT_BACKGROUND = 0xFFF7FCEF.toInt()

private val LightTones = lightColorScheme(
    primary = Color(0xFF38682C), onPrimary = Color.White,
    primaryContainer = Color(0xFFB9F0A4), onPrimaryContainer = Color(0xFF062100),
    secondary = Color(0xFF53634C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5E8C9), onSecondaryContainer = Color(0xFF111F0D),
    tertiary = Color(0xFF386566), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFBAEAEB), onTertiaryContainer = Color(0xFF002020),
    background = Color(BROWSER_SEAL_LIGHT_BACKGROUND), onBackground = Color(0xFF191D17),
    surface = Color(BROWSER_SEAL_LIGHT_BACKGROUND), onSurface = Color(0xFF191D17),
    surfaceVariant = Color(0xFFDDE5D6), onSurfaceVariant = Color(0xFF414A3E),
    surfaceDim = Color(0xFFD7DED2), surfaceBright = Color(BROWSER_SEAL_LIGHT_BACKGROUND),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F5E9),
    surfaceContainer = Color(0xFFEBF0E4), surfaceContainerHigh = Color(0xFFE5EADE),
    surfaceContainerHighest = Color(0xFFDFE4D9),
    outline = Color(0xFF727A6D), outlineVariant = Color(0xFFC1CABB),
    inverseSurface = Color(0xFF2D342B), inverseOnSurface = Color(0xFFF0F5E9),
    inversePrimary = Color(0xFF9FD48D),
)

private val DarkTones = darkColorScheme(
    primary = Color(0xFF9FD48D), onPrimary = Color(0xFF0D3807),
    primaryContainer = Color(0xFF225020), onPrimaryContainer = Color(0xFFB9F0A4),
    secondary = Color(0xFFB9CCAE), onSecondary = Color(0xFF253424),
    secondaryContainer = Color(0xFF3B4B36), onSecondaryContainer = Color(0xFFD5E8C9),
    tertiary = Color(0xFF9FCECF), onTertiary = Color(0xFF003738),
    tertiaryContainer = Color(0xFF1F4D4E), onTertiaryContainer = Color(0xFFBAEAEB),
    background = Color(BROWSER_SEAL_DARK_BACKGROUND), onBackground = Color(0xFFE1E8DA),
    surface = Color(BROWSER_SEAL_DARK_BACKGROUND), onSurface = Color(0xFFE1E8DA),
    surfaceVariant = Color(0xFF414A3E), onSurfaceVariant = Color(0xFFC1CABB),
    surfaceDim = Color(BROWSER_SEAL_DARK_BACKGROUND), surfaceBright = Color(0xFF363E34),
    surfaceContainerLowest = Color(0xFF0D140C), surfaceContainerLow = Color(0xFF192218),
    surfaceContainer = Color(0xFF1D271B), surfaceContainerHigh = Color(0xFF283226),
    surfaceContainerHighest = Color(0xFF333D31),
    outline = Color(0xFF8B9486), outlineVariant = Color(0xFF414A3E),
    inverseSurface = Color(0xFFE1E8DA), inverseOnSurface = Color(0xFF2D342B),
    inversePrimary = Color(0xFF38682C),
)

internal fun reivexBrowserSealColors(context: Context, dark: Boolean, dynamicColors: Boolean): ColorScheme {
    // The "Cores dinâmicas" preference controls the browser as well: when it is
    // off, the fixed Seal palette below is used instead of wallpaper colors.
    if (dynamicColors && Build.VERSION.SDK_INT >= 31) {
        val system = runCatching {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }.getOrNull()
        if (system != null && system.background != Color.Black) return system
    }
    return if (dark) DarkTones else LightTones
}
