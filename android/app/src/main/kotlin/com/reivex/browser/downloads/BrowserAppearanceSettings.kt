package com.reivex.browser.downloads

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material3.Icon
import com.reivex.browser.ui.theme.LocalReiVexLegacyBrowserChrome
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
    onDarkeningChanged: (BrowserPageDarkening.Mode) -> Unit = {},
    onChanged: (Boolean, Int) -> Unit = { _, _ -> },
) = ReiVexSettingsStyle {
    val context = LocalContext.current
    val app = context.applicationContext
    val preferences = preferencesOverride ?: remember(app) { app.getSharedPreferences(BROWSER_NAVIGATION_PREFS, Context.MODE_PRIVATE) }
    var desktop by remember(preferences) {
        mutableStateOf(runCatching { preferences.getBoolean(BROWSER_DESKTOP_DEFAULT, false) }.getOrDefault(false))
    }
    var textScale by remember(preferences) {
        mutableIntStateOf(browserTextScale(runCatching { preferences.getString(BROWSER_TEXT_SCALE, null) }.getOrNull()))
    }
    var darkening by remember(preferences) {
        mutableStateOf(BrowserPageDarkening.modeFrom(runCatching {
            preferences.getString(BrowserPageDarkening.PREF, null)
        }.getOrNull()))
    }
    val darkeningPolicy = remember(context, darkening) { BrowserPageDarkening.inspect(context, darkening) }
    val darkeningAvailable = darkeningPolicy.availability == BrowserPageDarkening.Availability.AVAILABLE &&
        darkeningPolicy.webViewThemeIsDark == true
    val legacy = LocalReiVexLegacyBrowserChrome.current
    val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Visualização de sites", onBack = onBack)
        Text(
            "Para JavaScript, imagens e cookies de terceiros por site, abra uma página HTTPS no navegador e use Controles deste site no menu.",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Column(
            Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsSectionLabel("Versão dos sites")
            ListItem(
                headlineContent = { Text("Preferir versão para computador") },
                leadingContent = if (legacy) null else ({ Icon(Icons.Rounded.DesktopWindows, contentDescription = null) }),
                supportingContent = { Text("Vale para novas guias normais. Você pode trocar a versão no menu de cada guia.") },
                trailingContent = { SettingsSwitch(checked = desktop, onCheckedChange = null) },
                modifier = Modifier.fillMaxWidth().toggleable(value = desktop, role = Role.Switch) { enabled ->
                    preferences.edit().putBoolean(BROWSER_DESKTOP_DEFAULT, enabled).apply()
                    desktop = enabled
                    onChanged(desktop, textScale)
                },
                colors = colors,
            )
            SettingsSectionLabel("Aparência do conteúdo")
            val darkeningChecked = darkening == BrowserPageDarkening.Mode.ALLOW_ALGORITHMIC_DARKENING
            val canToggleDarkening = darkeningAvailable || darkeningChecked
            ListItem(
                headlineContent = { Text("Escurecer sites compatíveis") },
                leadingContent = if (legacy) null else ({ Icon(Icons.Rounded.DarkMode, contentDescription = null) }),
                supportingContent = {
                    Text(when {
                        darkeningPolicy.availability != BrowserPageDarkening.Availability.AVAILABLE ->
                            "O WebView deste dispositivo não oferece essa opção."
                        !darkeningAvailable -> "Só funciona quando o tema nativo do WebView está escuro."
                        else -> "Não muda os menus do ReiVex. Sites com tema próprio ou que recusam esse recurso podem não mudar."
                    })
                },
                trailingContent = { SettingsSwitch(checked = darkeningChecked, onCheckedChange = null) },
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = darkeningChecked, role = Role.Switch, enabled = canToggleDarkening,
                ) { enabled ->
                    darkening = if (enabled) BrowserPageDarkening.Mode.ALLOW_ALGORITHMIC_DARKENING
                        else BrowserPageDarkening.Mode.RESPECT_SITE_AND_SYSTEM
                    preferences.edit().putString(BrowserPageDarkening.PREF, darkening.name).apply()
                    onDarkeningChanged(darkening)
                },
                colors = colors,
            )
            SettingsSectionLabel("Tamanho do texto", "Ajusta o texto nas guias normais sem mudar os menus do ReiVex.")
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BROWSER_TEXT_SCALE_CHOICES.forEach { scale ->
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
