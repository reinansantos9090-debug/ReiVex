package com.reivex.browser.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.theme.LocalReiVexLegacyBrowserChrome
import com.reivex.browser.ui.theme.LocalReiVexSealBrowserChrome
import com.reivex.browser.ui.theme.LocalReiVexOriginalPlayerChrome
import com.reivex.browser.ui.theme.ReiVexTokens

internal val LocalVexMonochromeSettings = staticCompositionLocalOf { false }

@Composable
internal fun vexSectionAccent(): Color {
    if (LocalVexMonochromeSettings.current) return MaterialTheme.colorScheme.primary
    if (!LocalReiVexOriginalPlayerChrome.current && !LocalReiVexLegacyBrowserChrome.current) return MaterialTheme.colorScheme.primary
    return if (MaterialTheme.colorScheme.background == Color.Black)
        ReiVexTokens.Colors.sectionAccent else ReiVexTokens.Colors.lightSectionAccent
}

/** Bounded toolbar with a natural multi-line layout at expanded font sizes. */
@Composable
internal fun VexScreenHeader(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val legacy = LocalReiVexOriginalPlayerChrome.current || LocalReiVexLegacyBrowserChrome.current ||
        LocalReiVexSealBrowserChrome.current
    Row(
        modifier = Modifier.fillMaxWidth()
            .heightIn(min = if (legacy) ReiVexTokens.Dimensions.topBarMinHeight else 64.dp)
            .padding(start = if (legacy || onBack == null) 0.dp else 4.dp, end = if (legacy) 8.dp else 4.dp),
        horizontalArrangement = Arrangement.spacedBy(if (legacy) 4.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(
                    if (legacy) Icons.AutoMirrored.Filled.ArrowBack
                    else Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Voltar",
                    tint = MaterialTheme.colorScheme.onSurface)
            }
        }
        Column(Modifier.weight(1f).padding(start = when {
            onBack == null -> 16.dp
            legacy -> 0.dp
            else -> 4.dp
        }, top = 8.dp, bottom = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        actions()
    }
}

@Composable
internal fun vexSectionTitleStyle(): TextStyle =
    MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium)

/** Groups adjacent rows without a separate card or a decorative border. */
@Composable
internal fun VexSectionLabel(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    val labelStyle = MaterialTheme.typography.labelLarge
    val legacy = LocalReiVexOriginalPlayerChrome.current || LocalReiVexLegacyBrowserChrome.current ||
        LocalReiVexSealBrowserChrome.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = if (legacy) labelStyle.copy(fontWeight = FontWeight.SemiBold) else vexSectionTitleStyle(),
            color = if (LocalVexMonochromeSettings.current) MaterialTheme.colorScheme.onSurfaceVariant else vexSectionAccent(),
            modifier = Modifier.semantics { heading() })
        if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Blue is reserved for the active state of a real switch, not every selected control. */
@Composable
internal fun VexToggle(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (LocalReiVexSealBrowserChrome.current && !LocalReiVexLegacyBrowserChrome.current &&
        !LocalReiVexOriginalPlayerChrome.current
    ) {
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = vexSectionAccent(),
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary, checkedBorderColor = Color.Transparent))
        return
    }
    if (!LocalReiVexOriginalPlayerChrome.current && !LocalReiVexLegacyBrowserChrome.current) {
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled,
            thumbContent = if (checked) ({
                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
            }) else null)
        return
    }
    Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled,
        colors = SwitchDefaults.colors(
            checkedTrackColor = vexSectionAccent(),
            checkedThumbColor = if (LocalVexMonochromeSettings.current) MaterialTheme.colorScheme.background else Color.White,
            checkedBorderColor = Color.Transparent,
        ))
}

@Composable
internal fun VexNavigationRow(
    icon: ImageVector,
    title: String,
    detail: String? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = colors.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun VexEmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    action: @Composable (() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth().padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action?.invoke()
    }
}


/** Empty library view: centered icon and a single message, without ornamental cards. */
@Composable
internal fun VexHistoryEmpty(text: String, icon: ImageVector, modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 360.dp).fillMaxWidth().padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.widthIn(max = 240.dp).fillMaxWidth(0.5f).aspectRatio(1f)
                    .padding(vertical = 20.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A focused, reversible choice. Operations requiring confirmation keep a dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VexChoiceSheet(
    title: String,
    onDismiss: () -> Unit,
    description: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val legacy = LocalReiVexLegacyBrowserChrome.current || LocalReiVexOriginalPlayerChrome.current ||
        LocalReiVexSealBrowserChrome.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = if (legacy) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        val gutter = if (legacy) 16.dp else 28.dp
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = gutter, end = gutter, bottom = if (legacy) 24.dp else 28.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() }.padding(vertical = 8.dp))
            if (!description.isNullOrBlank()) Text(description, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
            content()
        }
    }
}
