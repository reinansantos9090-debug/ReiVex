package com.reivex.browser.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reivex.browser.ui.components.LocalVexMonochromeSettings
import com.reivex.browser.ui.components.vexSectionTitleStyle
import com.reivex.browser.ui.theme.LocalReiVexLegacyBrowserChrome
import com.reivex.browser.ui.theme.LocalReiVexOriginalPlayerChrome
import com.reivex.browser.ui.theme.ReiVexTokens

/** Use the installed theme, including its contrast-aware Material roles. */
@Composable
internal fun ReiVexSettingsStyle(content: @Composable () -> Unit) {
    if (LocalReiVexLegacyBrowserChrome.current) LegacyBrowserSettingsStyle(content) else content()
}

@Composable
internal fun SettingsSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (LocalReiVexLegacyBrowserChrome.current) {
        LegacyBrowserSettingsSwitch(checked, onCheckedChange, modifier, enabled)
        return
    }
    Switch(
        checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled,
        thumbContent = if (checked) ({
            Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
        }) else null,
    )
}

/** One accessible switch target, including its title and explanation. */
@Composable
internal fun SettingsToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    onChange: (Boolean) -> Unit,
) = SettingsIconToggleRow(title, description, checked, enabled, icon, onChange)

@Composable
internal fun SettingsIconToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    enabled: Boolean,
    icon: ImageVector?,
    onChange: (Boolean) -> Unit,
) {
    val iconColor = settingsLeadingIconColor(enabled)
    val color = MaterialTheme.colorScheme.onBackground.let {
        if (enabled) it else it.copy(alpha = 0.62f)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(Modifier.padding(start = 8.dp, end = 16.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = iconColor)
            }
        } else {
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = color,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodyMedium, color = color)
        }
        SettingsSwitch(checked, onCheckedChange = null,
            modifier = Modifier.padding(start = 20.dp, end = 6.dp), enabled = enabled)
    }
}

/** Radio choice whose entire label and supporting text share the same touch target. */
@Composable
internal fun SettingsRadioRow(
    title: String,
    description: String? = null,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!description.isNullOrBlank()) Text(description, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RadioButton(selected = selected, onClick = null, enabled = enabled)
    }
}

@Composable
internal fun SettingsHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    compact: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    if (LocalReiVexLegacyBrowserChrome.current) {
        LegacyBrowserSettingsHeader(title, subtitle, onBack, compact, actions)
        return
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Voltar", tint = MaterialTheme.colorScheme.onSurface)
        }
        Column(Modifier.weight(1f).padding(start = if (onBack != null) 4.dp else 12.dp)) {
            Text(title, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() })
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        actions()
    }
}

@Composable
internal fun SettingsSectionLabel(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    val legacy = LocalReiVexLegacyBrowserChrome.current || LocalReiVexOriginalPlayerChrome.current
    Column(modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp)) {
        Text(title, style = if (legacy) MaterialTheme.typography.labelLarge else vexSectionTitleStyle(),
            color = if (LocalReiVexLegacyBrowserChrome.current) settingsSectionAccent() else MaterialTheme.colorScheme.primary,
            modifier = Modifier.semantics { heading() })
        if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
internal fun SettingsFlatRow(icon: ImageVector, title: String, description: String? = null, onClick: () -> Unit) {
    SettingsListRow(icon, title, description, category = false, enabled = true, onClick = onClick)
}

@Composable
internal fun SettingsCategoryRow(icon: ImageVector, title: String, preview: String, onClick: () -> Unit) {
    SettingsListRow(icon, title, preview, category = true, enabled = true, onClick = onClick)
}

@Composable
internal fun SettingsActionRow(
    title: String,
    description: String? = null,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
) {
    SettingsListRow(icon, title, description, category = false, enabled = enabled, onClick = onClick)
}

@Composable
private fun SettingsListRow(
    icon: ImageVector?,
    title: String,
    description: String?,
    category: Boolean,
    enabled: Boolean,
    onClick: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val contentColor = if (enabled) colors.onBackground else colors.onBackground.copy(alpha = 0.62f)
    val iconColor = if (category && enabled) colors.primary else settingsLeadingIconColor(enabled)
    val interaction = if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).then(interaction)
            .padding(horizontal = if (category) 16.dp else 8.dp, vertical = if (category) 20.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Box(Modifier.padding(start = if (category) 0.dp else 8.dp, end = 16.dp)) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp),
                    tint = iconColor)
            }
        } else {
            Spacer(Modifier.width(if (category) 0.dp else 8.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (category) 2.dp else 0.dp)) {
            Text(title, style = if (category) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = contentColor, maxLines = if (category) 1 else 2, overflow = TextOverflow.Ellipsis)
            if (!description.isNullOrBlank()) Text(description, style = MaterialTheme.typography.bodyMedium,
                color = if (category) colors.onSurfaceVariant else contentColor,
                maxLines = if (category) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun settingsLeadingIconColor(enabled: Boolean): Color {
    val colors = MaterialTheme.colorScheme
    if (!enabled) return colors.onBackground.copy(alpha = 0.62f)
    return if (LocalReiVexLegacyBrowserChrome.current || LocalReiVexOriginalPlayerChrome.current ||
        LocalVexMonochromeSettings.current
    ) colors.onBackground else colors.primary
}

// Browser-only copies of the pre-Seal settings treatment; no shared defaults leak into it.
@Composable
private fun LegacyBrowserSettingsStyle(content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    CompositionLocalProvider(LocalVexMonochromeSettings provides true) {
    MaterialTheme(
        colorScheme = colors.copy(
            primary = settingsForeground(),
            onPrimary = colors.background,
            primaryContainer = colors.surfaceContainerHigh,
            onPrimaryContainer = settingsForeground(),
            inversePrimary = colors.inverseOnSurface,
            surfaceTint = Color.Transparent,
        ),
        typography = type.copy(
            titleLarge = type.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold),
            titleMedium = type.titleMedium.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
            bodyLarge = type.bodyLarge.copy(fontSize = 16.sp, lineHeight = 22.sp),
            bodyMedium = type.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp),
            bodySmall = type.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
            labelLarge = type.labelLarge.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
        ),
        content = content,
    )
    }
}

@Composable
private fun settingsForeground(): Color = if (MaterialTheme.colorScheme.background == Color.Black)
    Color.White else MaterialTheme.colorScheme.onSurface

@Composable
private fun settingsSectionAccent(): Color = if (MaterialTheme.colorScheme.background == Color.Black)
    ReiVexTokens.Colors.sectionAccent else ReiVexTokens.Colors.lightSectionAccent

@Composable
private fun LegacyBrowserSettingsSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedTrackColor = settingsSectionAccent(), checkedThumbColor = Color.White,
            checkedBorderColor = Color.Transparent,
            uncheckedTrackColor = colors.surfaceContainerHigh,
            uncheckedThumbColor = colors.onSurfaceVariant,
            uncheckedBorderColor = colors.outlineVariant,
        ))
}

@Composable
private fun LegacyBrowserSettingsHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    compact: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar", tint = settingsForeground())
        }
        Column(Modifier.weight(1f).padding(start = if (onBack != null) 4.dp else 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge.copy(
                fontSize = if (compact) 22.sp else 20.sp,
                lineHeight = if (compact) 28.sp else 26.sp,
                fontWeight = FontWeight.SemiBold,
            ),
                modifier = Modifier.semantics { heading() })
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        actions()
    }
}
