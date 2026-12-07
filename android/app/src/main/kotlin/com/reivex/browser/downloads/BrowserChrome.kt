package com.reivex.browser.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@Composable
internal fun BrowserAddressBar(
    address: String,
    onAddressChange: (String) -> Unit,
    onGo: () -> Unit,
    httpsLoaded: Boolean,
    privateMode: Boolean = false,
    enabled: Boolean = true,
    onAddressFocus: (Boolean) -> Unit = {},
    actions: @Composable RowScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                when {
                    privateMode -> Icons.Outlined.VisibilityOff
                    httpsLoaded -> Icons.Outlined.Lock
                    else -> Icons.Outlined.Language
                },
                contentDescription = when {
                    privateMode -> "Guia privada"
                    httpsLoaded -> "Página HTTPS"
                    else -> "Endereço da web"
                },
                modifier = Modifier.size(20.dp),
                tint = if (privateMode) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = address,
                onValueChange = onAddressChange,
                modifier = Modifier.weight(1f).onFocusChanged { onAddressFocus(it.isFocused) },
                enabled = enabled,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { onGo() }),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (address.isBlank()) Text(
                            "Endereço ou pesquisa",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                        inner()
                    }
                },
            )
            actions()
        }
    }
}

@Composable
internal fun BrowserPageProgress(progress: Int, loading: Boolean) {
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if (loading) {
            if (progress in 1..99) LinearProgressIndicator(
                progress = { progress / 100f }, modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            ) else LinearProgressIndicator(
                Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        }
    }
}

@Composable
internal fun BrowserNavigationBar(
    canBack: Boolean, canForward: Boolean, tabCount: Int, home: Boolean, loading: Boolean,
    onBack: () -> Unit, onForward: () -> Unit, onHome: () -> Unit, onTabs: () -> Unit, onAction: () -> Unit,
    layout: BrowserToolbarCustomization.Layout = BrowserToolbarCustomization.defaultLayout,
    onBackLongClick: (() -> Unit)? = null,
    onForwardLongClick: (() -> Unit)? = null,
) {
    val chromeIconColors = IconButtonDefaults.iconButtonColors(
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically) {
        layout.visible.forEach { action ->
            when (action) {
                BrowserToolbarCustomization.Action.BACK ->
                    if (onBackLongClick == null) IconButton(onBack, modifier = Modifier.size(48.dp), enabled = canBack,
                        colors = chromeIconColors) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Voltar página", Modifier.size(22.dp))
                    } else Box(Modifier.size(48.dp).clip(CircleShape).combinedClickable(
                        enabled = canBack, role = Role.Button, onClick = onBack,
                        onLongClickLabel = "Ver histórico da guia", onLongClick = onBackLongClick,
                    ).alpha(if (canBack) 1f else 0.38f), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Voltar página", Modifier.size(22.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                BrowserToolbarCustomization.Action.FORWARD ->
                    if (onForwardLongClick == null) IconButton(onForward, modifier = Modifier.size(48.dp), enabled = canForward,
                        colors = chromeIconColors) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, "Avançar página", Modifier.size(22.dp))
                    } else Box(Modifier.size(48.dp).clip(CircleShape).combinedClickable(
                        enabled = canForward, role = Role.Button, onClick = onForward,
                        onLongClickLabel = "Ver histórico da guia", onLongClick = onForwardLongClick,
                    ).alpha(if (canForward) 1f else 0.38f), contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowForward, "Avançar página", Modifier.size(22.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                BrowserToolbarCustomization.Action.HOME ->
                    IconButton(onHome, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Home, "Início do navegador", Modifier.size(22.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                BrowserToolbarCustomization.Action.TABS ->
                    Surface(
                        onClick = onTabs,
                        modifier = Modifier.size(48.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Surface(
                                modifier = Modifier.size(32.dp),
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(if (tabCount > 99) "99+" else "$tabCount", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                BrowserToolbarCustomization.Action.PRIMARY ->
                    IconButton(onAction, modifier = Modifier.size(48.dp)) {
                        val icon = if (home) Icons.Outlined.Download else if (loading) Icons.Outlined.Close else Icons.Outlined.Refresh
                        val label = if (home) "Downloads" else if (loading) "Parar carregamento" else "Atualizar página"
                        Icon(icon, label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
            }
        }
    }
}
