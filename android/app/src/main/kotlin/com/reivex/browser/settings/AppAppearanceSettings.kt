package com.reivex.browser.settings

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Column
import android.os.Build
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.reivex.browser.ui.preferences.ReiVexAppearancePreferences
import com.reivex.browser.ui.preferences.ReiVexLauncherIcon
import com.reivex.browser.ui.preferences.ReiVexLauncherIcons

/** Appearance controls shared by the app entry points. */
@Composable
internal fun AppAppearanceSettings(onBack: () -> Unit) {
    SettingsNavLayout("Aparência", onBack) {
        SettingsSectionLabel("Personalização")
        AppAppearanceControls()
    }
}

@Composable
internal fun AppAppearanceControls() {
    val context = LocalContext.current
    val preferences = remember(context) { ReiVexAppearancePreferences(context) }
    var theme by remember(preferences) { mutableStateOf(preferences.themeMode()) }
    var dynamic by remember(preferences) { mutableStateOf(preferences.dynamicColors()) }
    var chooseTheme by remember { mutableStateOf(false) }
    val launcher = remember(context) { ReiVexLauncherIcons(context) }
    var launcherIcon by remember(launcher) { mutableStateOf(launcher.current()) }
    var chooseIcon by remember { mutableStateOf(false) }
    var pendingIcon by remember { mutableStateOf<ReiVexLauncherIcon?>(null) }
    var iconError by remember { mutableStateOf(false) }

    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                "theme_mode" -> theme = preferences.themeMode()
                ReiVexAppearancePreferences.KEY_DYNAMIC_COLORS -> dynamic = preferences.dynamicColors()
            }
        }
        preferences.addListener(listener)
        onDispose { preferences.removeListener(listener) }
    }
    if (Build.VERSION.SDK_INT >= 31) {
        SettingsIconToggleRow(
            title = "Cores dinâmicas",
            description = "Usar as cores do papel de parede no aplicativo, incluindo o navegador",
            checked = dynamic,
            enabled = true,
            icon = Icons.Rounded.Palette,
        ) { enabled ->
            preferences.setDynamicColors(enabled)
            dynamic = enabled
        }
    }
    SettingsFlatRow(
        when (theme) {
            ReiVexAppearancePreferences.THEME_LIGHT -> Icons.Rounded.LightMode
            ReiVexAppearancePreferences.THEME_SYSTEM -> Icons.Rounded.Contrast
            else -> Icons.Rounded.DarkMode
        },
        "Tema do aplicativo", themeLabel(theme),
    ) { chooseTheme = true }
    SettingsActionRow("Idioma", "Português (Brasil). O ReiVex ainda não oferece outros idiomas.",
        icon = Icons.Rounded.Language)
    SettingsFlatRow(Icons.Rounded.Apps, "Ícone do aplicativo", launcherIcon?.label ?: "Selecione um ícone") {
        pendingIcon = launcherIcon
        iconError = false
        chooseIcon = true
    }

    if (chooseIcon) {
        VexAlertDialog(
            onDismissRequest = { chooseIcon = false },
            title = { Text("Ícone do aplicativo") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    Text("O novo ícone pode demorar a aparecer. Se o atalho antigo sumir da tela inicial, adicione o ReiVex novamente pelo menu de aplicativos.")
                    SettingsRadioRow("Oficial", "Fundo colorido", pendingIcon == ReiVexLauncherIcon.OFFICIAL) {
                        pendingIcon = ReiVexLauncherIcon.OFFICIAL
                    }
                    SettingsRadioRow("Fundo preto", "Mesmo símbolo do ReiVex", pendingIcon == ReiVexLauncherIcon.BLACK) {
                        pendingIcon = ReiVexLauncherIcon.BLACK
                    }
                    if (iconError) Text(
                        "O Android não confirmou a alteração. Tente novamente.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = pendingIcon != null && pendingIcon != launcherIcon,
                    onClick = {
                        pendingIcon?.let { choice ->
                            if (launcher.select(choice)) {
                                launcherIcon = choice
                                chooseIcon = false
                            } else {
                                launcherIcon = launcher.current()
                                iconError = true
                            }
                        }
                    },
                ) { Text("Aplicar") }
            },
            dismissButton = { TextButton(onClick = { chooseIcon = false }) { Text("Cancelar") } },
        )
    }

    if (chooseTheme) {
        VexAlertDialog(
            onDismissRequest = { chooseTheme = false },
            title = { Text("Tema do aplicativo") },
            text = {
                Column {
                    SettingsRadioRow("Escuro", "Tons escuros do Material You", theme == ReiVexAppearancePreferences.THEME_DARK) {
                        preferences.setThemeMode(ReiVexAppearancePreferences.THEME_DARK)
                        theme = ReiVexAppearancePreferences.THEME_DARK
                        chooseTheme = false
                    }
                    SettingsRadioRow("Claro", "Usar cores claras", theme == ReiVexAppearancePreferences.THEME_LIGHT) {
                        preferences.setThemeMode(ReiVexAppearancePreferences.THEME_LIGHT)
                        theme = ReiVexAppearancePreferences.THEME_LIGHT
                        chooseTheme = false
                    }
                    SettingsRadioRow("Seguir o sistema", "Acompanhar o tema do Android", theme == ReiVexAppearancePreferences.THEME_SYSTEM) {
                        preferences.setThemeMode(ReiVexAppearancePreferences.THEME_SYSTEM)
                        theme = ReiVexAppearancePreferences.THEME_SYSTEM
                        chooseTheme = false
                    }
                }
            },
            confirmButton = { TextButton(onClick = { chooseTheme = false }) { Text("Fechar") } },
        )
    }
}

private fun themeLabel(mode: String): String = when (mode) {
    ReiVexAppearancePreferences.THEME_LIGHT -> "Claro"
    ReiVexAppearancePreferences.THEME_SYSTEM -> "Seguir o sistema"
    else -> "Escuro"
}
