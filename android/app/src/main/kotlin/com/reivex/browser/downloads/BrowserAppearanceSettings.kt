package com.reivex.browser.downloads

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.reivex.browser.settings.ReiVexSettingsStyle
import com.reivex.browser.settings.SettingsHeader
import com.reivex.browser.settings.SettingsSectionLabel
import com.reivex.browser.settings.SettingsSwitch

@Composable
internal fun BrowserAppearanceSettings(
    onBack: () -> Unit,
    preferencesOverride: android.content.SharedPreferences? = null,
    onChanged: (Boolean, Int) -> Unit = { _, _ -> },
) = ReiVexSettingsStyle {
    val app = LocalContext.current.applicationContext
    val preferences = preferencesOverride ?: remember(app) { app.getSharedPreferences(BROWSER_NAVIGATION_PREFS, Context.MODE_PRIVATE) }
    var desktop by remember(preferences) {
        mutableStateOf(runCatching { preferences.getBoolean(BROWSER_DESKTOP_DEFAULT, false) }.getOrDefault(false))
    }
    var textScale by remember(preferences) {
        mutableIntStateOf(browserTextScale(runCatching { preferences.getString(BROWSER_TEXT_SCALE, null) }.getOrNull()))
    }
    val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Visualização de sites", onBack = onBack)
        Column(
            Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingsSectionLabel("Versão dos sites")
            ListItem(
                headlineContent = { Text("Preferir versão para computador") },
                supportingContent = { Text("Vale para novas guias normais. Você pode trocar a versão no menu de cada guia.") },
                trailingContent = { SettingsSwitch(checked = desktop, onCheckedChange = null) },
                modifier = Modifier.fillMaxWidth().toggleable(value = desktop, role = Role.Switch) { enabled ->
                    preferences.edit().putBoolean(BROWSER_DESKTOP_DEFAULT, enabled).apply()
                    desktop = enabled
                    onChanged(desktop, textScale)
                },
                colors = colors,
            )
            HorizontalDivider()
            SettingsSectionLabel("Tamanho do texto", "Ajusta o texto nas guias normais sem mudar os menus do ReiVex.")
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                listOf(100, 115, 130, 150).forEachIndexed { index, scale ->
                    if (index > 0) HorizontalDivider()
                    val selected = textScale == scale
                    ListItem(
                        headlineContent = { Text(if (scale == 100) "100% (padrão)" else "$scale%") },
                        leadingContent = { RadioButton(selected = selected, onClick = null) },
                        modifier = Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton) {
                            if (!selected) {
                                preferences.edit().putString(BROWSER_TEXT_SCALE, scale.toString()).apply()
                                textScale = scale
                                onChanged(desktop, textScale)
                            }
                        },
                        colors = colors,
                    )
                }
            }
        }
    }
}
