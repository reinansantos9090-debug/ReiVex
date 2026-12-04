package com.reivex.browser.settings

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.MotionPhotosOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
import com.reivex.browser.ui.preferences.ReiVexAppearancePreferences
import com.reivex.browser.ui.preferences.ReiVexLauncherIcon
import com.reivex.browser.ui.preferences.ReiVexLauncherIcons

/** Appearance controls shared by the app entry points. */
@Composable
internal fun AppAppearanceSettings(onBack: () -> Unit) {
    SettingsNavLayout("Aparência e Tema", onBack) { AppAppearanceControls() }
}

@Composable
internal fun AppAppearanceControls() {
    val context = LocalContext.current
    val preferences = remember(context) { ReiVexAppearancePreferences(context) }
    var theme by remember(preferences) { mutableStateOf(preferences.themeMode()) }
    var reduceMotion by remember(preferences) { mutableStateOf(preferences.animationsDisabled()) }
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
                "reduce_motion" -> reduceMotion = preferences.animationsDisabled()
            }
        }
        preferences.addListener(listener)
        onDispose { preferences.removeListener(listener) }
    }
    SettingsFlatRow(
        when (theme) {
            ReiVexAppearancePreferences.THEME_LIGHT -> Icons.Filled.LightMode
            ReiVexAppearancePreferences.THEME_SYSTEM -> Icons.Filled.Contrast
            else -> Icons.Filled.DarkMode
        },
        "Tema do aplicativo", themeLabel(theme),
    ) { chooseTheme = true }
    ListItem(
        headlineContent = { Text("Idioma") },
        supportingContent = { Text("Português (Brasil). O ReiVex ainda não oferece outros idiomas.") },
        leadingContent = { Icon(Icons.Filled.Language, null, tint = MaterialTheme.colorScheme.primary) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
    )
    ListItem(
        headlineContent = { Text("Reduzir animações") },
        supportingContent = { Text("Desativa as transições entre telas e respeita a redução de movimento do Android.") },
        leadingContent = { Icon(Icons.Filled.MotionPhotosOff, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = {
            Switch(checked = reduceMotion, onCheckedChange = {
                reduceMotion = it
                preferences.setAnimationsDisabled(it)
            })
        },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
    )
    SettingsFlatRow(Icons.Filled.Apps, "Ícone do aplicativo", launcherIcon?.label ?: "Selecione um ícone") {
        pendingIcon = launcherIcon
        iconError = false
        chooseIcon = true
    }

    if (chooseIcon) {
        AlertDialog(
            onDismissRequest = { chooseIcon = false },
            title = { Text("Ícone do aplicativo") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("O novo ícone pode demorar a aparecer. Se o atalho antigo sumir da tela inicial, adicione o ReiVex novamente pelo menu de aplicativos.")
                    ThemeChoice("Oficial", "Fundo colorido", pendingIcon == ReiVexLauncherIcon.OFFICIAL) {
                        pendingIcon = ReiVexLauncherIcon.OFFICIAL
                    }
                    ThemeChoice("Fundo preto", "Mesmo símbolo do ReiVex", pendingIcon == ReiVexLauncherIcon.BLACK) {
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
        AlertDialog(
            onDismissRequest = { chooseTheme = false },
            title = { Text("Tema do aplicativo") },
            text = {
                Column {
                    ThemeChoice("Escuro", "Preto AMOLED", theme == ReiVexAppearancePreferences.THEME_DARK) {
                        preferences.setThemeMode(ReiVexAppearancePreferences.THEME_DARK)
                        theme = ReiVexAppearancePreferences.THEME_DARK
                        chooseTheme = false
                    }
                    ThemeChoice("Claro", "Usar cores claras", theme == ReiVexAppearancePreferences.THEME_LIGHT) {
                        preferences.setThemeMode(ReiVexAppearancePreferences.THEME_LIGHT)
                        theme = ReiVexAppearancePreferences.THEME_LIGHT
                        chooseTheme = false
                    }
                    ThemeChoice("Seguir o sistema", "Acompanhar o tema do Android", theme == ReiVexAppearancePreferences.THEME_SYSTEM) {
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

@Composable
private fun ThemeChoice(title: String, description: String, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        trailingContent = { RadioButton(selected = selected, onClick = null) },
        modifier = Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    )
}

private fun themeLabel(mode: String): String = when (mode) {
    ReiVexAppearancePreferences.THEME_LIGHT -> "Claro"
    ReiVexAppearancePreferences.THEME_SYSTEM -> "Seguir o sistema"
    else -> "Escuro (preto AMOLED)"
}
