package com.reivex.browser.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils

// Platform Monet on supported devices; an independently specified green-tonal
// fallback gives older devices the same role hierarchy, not a black canvas.
internal const val TONAL_DARK_BACKGROUND = 0xFF0F0F12.toInt()
internal const val TONAL_LIGHT_BACKGROUND = 0xFFFCF9F2.toInt()

private val LightTones = lightColorScheme(
    primary = Color(0xFF38682C), onPrimary = Color.White,
    primaryContainer = Color(0xFFB9F0A4), onPrimaryContainer = Color(0xFF062100),
    secondary = Color(0xFF53634C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5E8C9), onSecondaryContainer = Color(0xFF111F0D),
    tertiary = Color(0xFF386566), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFBAEAEB), onTertiaryContainer = Color(0xFF002020),
    background = Color(TONAL_LIGHT_BACKGROUND), onBackground = Color(0xFF191D17),
    surface = Color(TONAL_LIGHT_BACKGROUND), onSurface = Color(0xFF191D17),
    surfaceVariant = Color(0xFFDDE5D6), onSurfaceVariant = Color(0xFF414A3E),
    surfaceDim = Color(0xFFD7DED2), surfaceBright = Color(TONAL_LIGHT_BACKGROUND),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F5E9),
    surfaceContainer = Color(0xFFEBF0E4), surfaceContainerHigh = Color(0xFFE5EADE),
    surfaceContainerHighest = Color(0xFFDFE4D9),
    outline = Color(0xFF727A6D), outlineVariant = Color(0xFFC1CABB),
    inverseSurface = Color(0xFF2D342B), inverseOnSurface = Color(0xFFF0F5E9),
    inversePrimary = Color(0xFF9FD48D),
)

private val DarkTones = darkColorScheme(
    primary = Color(0xFFC0C6DC), onPrimary = Color(0xFF283246),
    primaryContainer = Color(0xFF394257), onPrimaryContainer = Color(0xFFDCE2FA),
    secondary = Color(0xFFC6C6D0), onSecondary = Color(0xFF2F3039),
    secondaryContainer = Color(0xFF454651), onSecondaryContainer = Color(0xFFE3E2EC),
    tertiary = Color(0xFF9FCECF), onTertiary = Color(0xFF003738),
    tertiaryContainer = Color(0xFF1F4D4E), onTertiaryContainer = Color(0xFFBAEAEB),
    background = Color(TONAL_DARK_BACKGROUND), onBackground = Color(0xFFE3E2E6),
    surface = Color(TONAL_DARK_BACKGROUND), onSurface = Color(0xFFE3E2E6),
    surfaceVariant = Color(0xFF1A1A20), onSurfaceVariant = Color(0xFFC5C5D0),
    surfaceDim = Color(TONAL_DARK_BACKGROUND), surfaceBright = Color(0xFF20202A),
    surfaceContainerLowest = Color(TONAL_DARK_BACKGROUND), surfaceContainerLow = Color(0xFF141419),
    surfaceContainer = Color(0xFF1A1A20), surfaceContainerHigh = Color(0xFF20202A),
    surfaceContainerHighest = Color(0xFF262633),
    outline = Color(0xFF929098), outlineVariant = Color(0xFF2A2A35),
    inverseSurface = Color(0xFFE3E2E6), inverseOnSurface = Color(0xFF2D342B),
    inversePrimary = Color(0xFF38682C),
)

internal data class ReiVexTonalSchemes(val content: ColorScheme, val navigation: ColorScheme)

internal fun reivexTonalColorScheme(context: Context, dark: Boolean, dynamic: Boolean = false): ColorScheme =
    reivexTonalSchemes(context, dark, dynamic).content

internal fun reivexTonalSchemes(context: Context, dark: Boolean, dynamic: Boolean): ReiVexTonalSchemes {
    if (dynamic && Build.VERSION.SDK_INT >= 31) {
        val system = runCatching {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }.getOrNull()
        if (system != null && system.background != Color.Black) {
            val canvas = tonalCanvasRoles(system, dark)
            return ReiVexTonalSchemes(canvas, canvas)
        }
    }
    val original = tonalCanvasRoles(if (dark) DarkTones else LightTones, dark, fixedPalette = true)
    return ReiVexTonalSchemes(reivexFixedAccentScheme(original, dark), original)
}

// Blue accent pairs from the YTDLnis visual reference; ReiVex keeps its own neutral surfaces,
// typography, error colors and both existing navigation treatments.
internal fun reivexFixedAccentScheme(base: ColorScheme, dark: Boolean): ColorScheme = if (dark) {
    base.copy(
        primary = Color(0xFFB0C6FF), onPrimary = Color(0xFF002D6F),
        primaryContainer = Color(0xFF00429B), onPrimaryContainer = Color(0xFFD9E2FF),
        secondary = Color(0xFFC0C6DC), onSecondary = Color(0xFF293042),
        secondaryContainer = Color(0xFF404659), onSecondaryContainer = Color(0xFFDCE2F9),
        tertiary = Color(0xFFE0BBDD), onTertiary = Color(0xFF412742),
        tertiaryContainer = Color(0xFF593D5A), onTertiaryContainer = Color(0xFFFDD7FA),
        inversePrimary = Color(0xFF0058CB), surfaceTint = Color(0xFFB0C6FF),
    )
} else {
    base.copy(
        primary = Color(0xFF0058CB), onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFD9E2FF), onPrimaryContainer = Color(0xFF001945),
        secondary = Color(0xFF575E71), onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFDCE2F9), onSecondaryContainer = Color(0xFF141B2C),
        tertiary = Color(0xFF725572), onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFFDD7FA), onTertiaryContainer = Color(0xFF2A132C),
        inversePrimary = Color(0xFFB0C6FF), surfaceTint = Color(0xFF0058CB),
    )
}

// Keep every raised surface on the same neutral ramp, with the reference's
// lightness stops. Platform accents and contrast roles remain wallpaper-derived.
private fun tonalCanvasRoles(scheme: ColorScheme, dark: Boolean, fixedPalette: Boolean = false): ColorScheme {
    val lab = DoubleArray(3)
    ColorUtils.colorToLAB(scheme.surface.toArgb(), lab)
    fun tone(lightness: Double): Color = Color(ColorUtils.LABToColor(lightness, lab[1], lab[2]))
    // Dark canvas/cards match the approved Arquivos mockup on every screen;
    // dynamic colors may still tint accents, never the dark background.
    val canvas = if (dark) Color(TONAL_DARK_BACKGROUND)
        else if (fixedPalette) scheme.background else tone(98.0)
    return scheme.copy(
        background = canvas,
        surface = canvas,
        surfaceVariant = if (dark) Color(0xFF1A1A20) else scheme.surfaceVariant,
        surfaceBright = if (dark) Color(0xFF20202A) else canvas,
        surfaceDim = if (dark) canvas else tone(87.0),
        surfaceContainerLowest = if (dark) canvas else Color.White,
        surfaceContainerLow = if (dark) Color(0xFF141419) else tone(96.0),
        surfaceContainer = if (dark) Color(0xFF1A1A20) else tone(94.0),
        surfaceContainerHigh = if (dark) Color(0xFF20202A) else tone(92.0),
        surfaceContainerHighest = if (dark) Color(0xFF262633) else tone(90.0),
        outlineVariant = if (dark) Color(0xFF2A2A35) else scheme.outlineVariant,
    )
}
