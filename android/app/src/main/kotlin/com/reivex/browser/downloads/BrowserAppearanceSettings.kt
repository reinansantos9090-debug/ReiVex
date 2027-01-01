package com.reivex.browser.downloads

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material3.Icon
import com.reivex.browser.ui.theme.LocalReiVexLegacyBrowserChrome
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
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
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.settings.ReiVexSettingsStyle
import com.reivex.browser.settings.SettingsHeader
import com.reivex.browser.settings.SettingsSectionLabel
import com.reivex.browser.settings.SettingsSwitch

@Composable
internal fun BrowserAppearanceSettings(
    onBack: () -> Unit,
    preferencesOverride: android.content.SharedPreferences? = null,
    onDarkeningChanged: (BrowserPageDarkening.Mode) -> Unit = {},
    userAgentProfileId: String? = null,
    onUserAgentChanged: (String?) -> Unit = {},
    onChanged: (Boolean, Int) -> Unit = { _, _ -> },
) = ReiVexSettingsStyle {
    val context = LocalContext.current
    val app = context.applicationContext
    val preferences = preferencesOverride ?: remember(app) { app.getSharedPreferences(BROWSER_NAVIGATION_PREFS, Context.MODE_PRIVATE) }
    val profiles = remember(app) { BrowserProfileRepository(app) }
    val agentProfile = remember(profiles, userAgentProfileId) {
        profiles.selectedProfileOrNull()?.takeIf { userAgentProfileId == null || userAgentProfileId == it.id }
    }
    val agentPreferences = remember(app, agentProfile) {
        agentProfile?.let { BrowserCustomUserAgent.sessionPreferences(app, it.id) }
    }
    var customAgent by remember(agentPreferences) { mutableStateOf(BrowserCustomUserAgent.read(agentPreferences)) }
    var editAgent by remember(agentPreferences) { mutableStateOf(false) }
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
    val legacy = false
    val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        SettingsHeader("Visualização de sites", onBack = onBack)
        Text(
            "Para JavaScript, imagens e cookies de terceiros por site, abra uma página HTTPS no navegador e use Controles deste site no menu.",
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Column(
            Modifier.weight(1f).widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SettingsSectionLabel("Versão dos sites")
            ListItem(
                headlineContent = { Text("Preferir versão para computador") },
                leadingContent = if (legacy) null else ({ Icon(Icons.Rounded.DesktopWindows, contentDescription = null) }),
                supportingContent = { Text("Vale para novas guias normais. Você pode trocar a versão no menu de cada guia.") },
                trailingContent = { SettingsSwitch(checked = desktop, onCheckedChange = null) },
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).toggleable(value = desktop, role = Role.Switch) { enabled ->
                    preferences.edit().putBoolean(BROWSER_DESKTOP_DEFAULT, enabled).apply()
                    desktop = enabled
                    onChanged(desktop, textScale)
                },
                colors = colors,
            )
            if (agentProfile != null && agentPreferences != null) {
                ListItem(
                    headlineContent = { Text("User-Agent do navegador") },
                    supportingContent = {
                        val selection = if (customAgent == null) "Padrão" else "Personalizado"
                        Text("$selection · Perfil: ${agentProfile.label}")
                    },
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { editAgent = true },
                    colors = colors,
                )
            }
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
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).toggleable(
                    value = darkeningChecked, role = Role.Switch, enabled = canToggleDarkening,
                ) { enabled ->
                    darkening = if (enabled) BrowserPageDarkening.Mode.ALLOW_ALGORITHMIC_DARKENING
                        else BrowserPageDarkening.Mode.RESPECT_SITE_AND_SYSTEM
                    preferences.edit().putString(BrowserPageDarkening.PREF, darkening.name).apply()
                    onDarkeningChanged(darkening)
                },
                colors = colors,
            )
            BrowserMaintenanceAppearanceSettings()
            SettingsSectionLabel("Tamanho do texto", "Ajusta o texto nas guias normais sem mudar os menus do ReiVex.")
            Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BROWSER_TEXT_SCALE_CHOICES.forEach { scale ->
                    val selected = textScale == scale
                    ListItem(
                        headlineContent = { Text(if (scale == 100) "100% (padrão)" else "$scale%") },
                        leadingContent = { RadioButton(selected = selected, onClick = null) },
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).selectable(selected = selected, role = Role.RadioButton) {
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
    if (editAgent && agentProfile != null && agentPreferences != null) {
        BrowserUserAgentDialog(
            current = customAgent,
            onDismiss = { editAgent = false },
            onSave = { value ->
                val saved = profiles.selectedProfileOrNull()?.id == agentProfile.id &&
                    BrowserCustomUserAgent.save(agentPreferences, value)
                if (saved) {
                    customAgent = BrowserCustomUserAgent.read(agentPreferences)
                    onUserAgentChanged(customAgent)
                    editAgent = false
                }
                saved
            },
        )
    }

}

@Composable
private fun BrowserUserAgentDialog(
    current: String?,
    onDismiss: () -> Unit,
    onSave: (String?) -> Boolean,
) {
    var draft by remember(current) { mutableStateOf(current.orEmpty()) }
    var failedSave by remember { mutableStateOf(false) }
    val validated = BrowserCustomUserAgent.validate(draft)
    val invalid = draft.isNotEmpty() && validated == null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("User-Agent do navegador") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Altera a identificação enviada aos sites e aos recursos que eles carregam nas guias normais deste perfil. Não vale para a sessão privada, links recebidos com cabeçalhos próprios ou o gerenciador de downloads.")
                Text("Recarregue a página ou abra outra guia para aplicar. Não informe senhas, cookies nem tokens.")
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.take(BrowserCustomUserAgent.MAX_LENGTH + 1)
                        failedSave = false
                    },
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)),
                    label = { Text("Identificação personalizada") },
                    minLines = 2,
                    maxLines = 4,
                    isError = invalid,
                    supportingText = {
                        if (invalid) Text("Use até 512 caracteres ASCII imprimíveis, em uma única linha.")
                        else Text("Quando personalizado, substitui a identificação móvel ou desktop, mas não muda o tamanho da página.")
                    },
                )
                if (current != null) TextButton(onClick = { failedSave = !onSave(null) }) {
                    Text("Restaurar padrão")
                }
                if (failedSave) Text(
                    "Não foi possível atualizar este perfil. Reabra as configurações e tente novamente.",
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = validated != null,
                onClick = { validated?.let { failedSave = !onSave(it) } },
            ) { Text("Salvar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
