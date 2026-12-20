package com.reivex.browser.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.Window
import androidx.annotation.Keep
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDirection
import androidx.core.view.WindowCompat
import com.reivex.browser.ui.preferences.ReiVexAppearancePreferences

private val ReiVexLightColorScheme = lightColorScheme(
    primary = ReiVexTokens.Colors.lightPrimary,
    surfaceTint = Color.Transparent,
    onPrimary = ReiVexTokens.Colors.lightOnPrimary,
    primaryContainer = ReiVexTokens.Colors.lightPrimaryContainer,
    onPrimaryContainer = ReiVexTokens.Colors.lightOnPrimaryContainer,
    secondary = ReiVexTokens.Colors.lightSecondary,
    onSecondary = ReiVexTokens.Colors.lightOnSecondary,
    secondaryContainer = ReiVexTokens.Colors.lightSecondaryContainer,
    onSecondaryContainer = ReiVexTokens.Colors.lightOnSecondaryContainer,
    tertiary = ReiVexTokens.Colors.lightTertiary,
    onTertiary = ReiVexTokens.Colors.lightOnTertiary,
    tertiaryContainer = ReiVexTokens.Colors.lightTertiaryContainer,
    onTertiaryContainer = ReiVexTokens.Colors.lightOnTertiaryContainer,
    error = ReiVexTokens.Colors.lightError,
    onError = ReiVexTokens.Colors.lightOnError,
    errorContainer = ReiVexTokens.Colors.lightErrorContainer,
    onErrorContainer = ReiVexTokens.Colors.lightOnErrorContainer,
    background = ReiVexTokens.Colors.lightBackground,
    onBackground = ReiVexTokens.Colors.lightOnBackground,
    surface = ReiVexTokens.Colors.lightSurface,
    onSurface = ReiVexTokens.Colors.lightOnSurface,
    surfaceVariant = ReiVexTokens.Colors.lightSurfaceVariant,
    surfaceDim = ReiVexTokens.Colors.lightSurfaceVariant,
    surfaceBright = ReiVexTokens.Colors.lightSurface,
    surfaceContainerLowest = ReiVexTokens.Colors.lightSurface,
    surfaceContainerLow = ReiVexTokens.Colors.lightSurfaceVariant,
    surfaceContainer = ReiVexTokens.Colors.lightSurfaceVariant,
    surfaceContainerHigh = ReiVexTokens.Colors.lightSurfaceVariant,
    surfaceContainerHighest = ReiVexTokens.Colors.lightSurfaceDialog,
    onSurfaceVariant = ReiVexTokens.Colors.lightMuted,
    outline = ReiVexTokens.Colors.lightOutline,
    outlineVariant = ReiVexTokens.Colors.lightDivider,
    inverseSurface = ReiVexTokens.Colors.inverseSurface,
    inverseOnSurface = ReiVexTokens.Colors.inverseOnSurface,
    inversePrimary = ReiVexTokens.Colors.inversePrimary,
    scrim = ReiVexTokens.Colors.overlay,
)

private val ReiVexDarkColorScheme = darkColorScheme(
    primary = ReiVexTokens.Colors.primary,
    surfaceTint = Color.Transparent,
    onPrimary = ReiVexTokens.Colors.onPrimary,
    primaryContainer = ReiVexTokens.Colors.primaryContainer,
    onPrimaryContainer = ReiVexTokens.Colors.onPrimaryContainer,
    secondary = ReiVexTokens.Colors.secondary,
    onSecondary = ReiVexTokens.Colors.onSecondary,
    secondaryContainer = ReiVexTokens.Colors.secondaryContainer,
    onSecondaryContainer = ReiVexTokens.Colors.onSecondaryContainer,
    tertiary = ReiVexTokens.Colors.tertiary,
    onTertiary = ReiVexTokens.Colors.onTertiary,
    tertiaryContainer = ReiVexTokens.Colors.tertiaryContainer,
    onTertiaryContainer = ReiVexTokens.Colors.onTertiaryContainer,
    error = ReiVexTokens.Colors.error,
    onError = ReiVexTokens.Colors.onError,
    errorContainer = ReiVexTokens.Colors.errorContainer,
    onErrorContainer = ReiVexTokens.Colors.onErrorContainer,
    background = ReiVexTokens.Colors.background,
    onBackground = ReiVexTokens.Colors.onBackground,
    surface = ReiVexTokens.Colors.surface,
    onSurface = ReiVexTokens.Colors.onSurface,
    surfaceVariant = ReiVexTokens.Colors.surfaceVariant,
    surfaceDim = ReiVexTokens.Colors.background,
    surfaceBright = ReiVexTokens.Colors.surfaceRaised,
    surfaceContainerLowest = ReiVexTokens.Colors.background,
    surfaceContainerLow = ReiVexTokens.Colors.backgroundSecondary,
    surfaceContainer = ReiVexTokens.Colors.surface,
    surfaceContainerHigh = ReiVexTokens.Colors.surfaceSheet,
    surfaceContainerHighest = ReiVexTokens.Colors.surfaceDialog,
    onSurfaceVariant = ReiVexTokens.Colors.muted,
    outline = ReiVexTokens.Colors.outline,
    outlineVariant = ReiVexTokens.Colors.divider,
    inverseSurface = ReiVexTokens.Colors.inverseSurface,
    inverseOnSurface = ReiVexTokens.Colors.inverseOnSurface,
    inversePrimary = ReiVexTokens.Colors.inversePrimary,
    scrim = ReiVexTokens.Colors.overlay,
)

private val LocalReiVexDarkTheme = staticCompositionLocalOf { true }
internal val LocalReiVexOriginalPlayerChrome = staticCompositionLocalOf { false }
internal val LocalReiVexLegacyBrowserChrome = staticCompositionLocalOf { false }
internal val LocalReiVexSealBrowserChrome = staticCompositionLocalOf { false }
internal val LocalReiVexMainNavigationColors = staticCompositionLocalOf<ColorScheme?> { null }

@OptIn(ExperimentalTextApi::class)
private val ReiVexAppTypography = Typography().let { base ->
    base.copy(
        bodyLarge = base.bodyLarge.copy(lineBreak = LineBreak.Paragraph, textDirection = TextDirection.Content),
        bodyMedium = base.bodyMedium.copy(lineBreak = LineBreak.Paragraph, textDirection = TextDirection.Content),
        bodySmall = base.bodySmall.copy(lineBreak = LineBreak.Paragraph, textDirection = TextDirection.Content),
    )
}
private val ReiVexAppShapes = Shapes()

/** Shared tonal UI, independent of the original video and audio player chrome. */
@Keep
@Composable
fun ReiVexComposeTheme(
    themeMode: String? = null,
    transparentWindow: Boolean = false,
    content: @Composable () -> Unit,
) = ReiVexTonalHost(themeMode, transparentWindow, sealBrowser = false, content = content)

/** Use the exact earlier Seal palette only inside the browser. */
@Composable
internal fun ReiVexSealBrowserTheme(content: @Composable () -> Unit) =
    ReiVexTonalHost(null, transparentWindow = false, sealBrowser = true, content = content)

@Composable
private fun ReiVexTonalHost(
    themeMode: String?,
    transparentWindow: Boolean,
    sealBrowser: Boolean,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val preferences = remember(context) { ReiVexAppearancePreferences(context) }
    var storedMode by remember(preferences) { mutableStateOf(preferences.themeMode()) }
    var dynamicColors by remember(preferences) { mutableStateOf(preferences.dynamicColors()) }
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == "theme_mode") storedMode = preferences.themeMode()
            if (key == ReiVexAppearancePreferences.KEY_DYNAMIC_COLORS) dynamicColors = preferences.dynamicColors()
        }
        preferences.addListener(listener)
        onDispose { preferences.removeListener(listener) }
    }
    val darkTheme = resolveReiVexDarkTheme(themeMode ?: storedMode, isSystemInDarkTheme())
    val configuration = LocalConfiguration.current
    val schemes = remember(context, configuration, darkTheme, dynamicColors, sealBrowser) {
        if (sealBrowser) {
            val browser = reivexBrowserSealColors(context, darkTheme, dynamicColors)
            ReiVexTonalSchemes(browser, browser)
        } else {
            reivexTonalSchemes(context, darkTheme, dynamicColors)
        }
    }
    val view = LocalView.current
    if (!transparentWindow) {
        val window = remember(view) { view.context.owningActivity()?.window }
        DisposableEffect(view, window, darkTheme) {
            if (window != null) WindowCompat.getInsetsController(window, view).apply {
                // Contrast only; fullscreen visibility and gesture insets remain owned by each host.
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
            onDispose { }
        }
    }
    CompositionLocalProvider(
        LocalReiVexDarkTheme provides darkTheme,
        LocalReiVexSealBrowserChrome provides sealBrowser,
        LocalReiVexMainNavigationColors provides schemes.navigation,
    ) {
        MaterialTheme(
            colorScheme = schemes.content,
            typography = ReiVexAppTypography,
            shapes = ReiVexAppShapes,
            content = {
                // Floating activities own their scrim. An opaque root view
                // would cover the caller even with windowIsTranslucent.
                val background = if (transparentWindow) Color.Transparent.toArgb()
                    else MaterialTheme.colorScheme.background.toArgb()
                DisposableEffect(view, background) {
                    view.rootView.setBackgroundColor(background)
                    onDispose { }
                }
                content()
            },
        )
    }
}

/** Keep the five-button strip on its previous palette, typography and shapes. */
@Composable
internal fun ReiVexPreservedBrowserNavigationChrome(content: @Composable () -> Unit) {
    val colors = if (LocalReiVexDarkTheme.current) ReiVexDarkColorScheme else ReiVexLightColorScheme
    CompositionLocalProvider(LocalReiVexLegacyBrowserChrome provides true) {
        MaterialTheme(colorScheme = colors, typography = ReiVexTokens.typography, shapes = ReiVexTokens.shapes) {
            Surface(Modifier.fillMaxWidth(), color = colors.background, contentColor = colors.onBackground, content = content)
        }
    }
}

/** The local playback host keeps its original colors, typography and shapes. */
@Composable
internal fun ReiVexOriginalPlayerTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalReiVexOriginalPlayerChrome provides true) {
        MaterialTheme(
            colorScheme = if (LocalReiVexDarkTheme.current) ReiVexDarkColorScheme else ReiVexLightColorScheme,
            typography = ReiVexTokens.typography,
            shapes = ReiVexTokens.shapes,
            content = content,
        )
    }
}

private fun Context.owningActivity(): Activity? {
    var candidate: Context = this
    while (candidate is ContextWrapper) {
        if (candidate is Activity) return candidate
        val base = candidate.baseContext ?: return null
        if (base === candidate) return null
        candidate = base
    }
    return null
}

/** Only shell windows with transparent system bars need to inherit Compose contrast. */
@Composable
internal fun ReiVexApplyLightSystemBars(window: Window) {
    val darkTheme = LocalReiVexDarkTheme.current
    val view = LocalView.current
    SideEffect {
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !darkTheme
            isAppearanceLightNavigationBars = !darkTheme
        }
    }
}
