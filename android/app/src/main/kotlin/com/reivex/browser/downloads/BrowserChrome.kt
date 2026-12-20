package com.reivex.browser.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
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
    centeredHome: Boolean = false,
    actions: @Composable RowScope.() -> Unit,
) {
    val foreground = if (centeredHome) Color.White else MaterialTheme.colorScheme.onSurface
    val hint = if (centeredHome) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        modifier = if (centeredHome) Modifier.fillMaxWidth()
            else Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        shape = if (centeredHome) CircleShape else MaterialTheme.shapes.extraLarge,
        color = if (centeredHome) Color(0xFF49494B) else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = hint,
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = if (centeredHome) 54.dp else 52.dp).padding(start = 14.dp, end = 4.dp),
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
                    else hint,
            )
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = address,
                onValueChange = onAddressChange,
                modifier = Modifier.weight(1f)
                    .semantics { contentDescription = "Endereço ou pesquisa" }
                    .onFocusChanged { onAddressFocus(it.isFocused) },
                enabled = enabled,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = foreground),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { onGo() }),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (address.isBlank()) Text(
                            "Endereço ou pesquisa",
                            // The field itself carries this label for screen readers;
                            // the visual placeholder must not announce it twice.
                            modifier = Modifier.clearAndSetSemantics {},
                            color = hint,
                            style = if (centeredHome) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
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
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically) {
        layout.visible.forEach { action ->
            when (action) {
                BrowserToolbarCustomization.Action.BACK ->
                    if (onBackLongClick == null) IconButton(onBack, modifier = Modifier.size(48.dp), enabled = canBack) {
                        Icon(Icons.Filled.ArrowBack, "Voltar página", Modifier.size(22.dp))
                    } else Box(Modifier.size(48.dp).clip(CircleShape).combinedClickable(
                        enabled = canBack, role = Role.Button, onClick = onBack,
                        onLongClickLabel = "Ver histórico da guia", onLongClick = onBackLongClick,
                    ).alpha(if (canBack) 1f else 0.38f), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.ArrowBack, "Voltar página", Modifier.size(22.dp))
                    }
                BrowserToolbarCustomization.Action.FORWARD ->
                    if (onForwardLongClick == null) IconButton(onForward, modifier = Modifier.size(48.dp), enabled = canForward) {
                        Icon(Icons.Filled.ArrowForward, "Avançar página", Modifier.size(22.dp))
                    } else Box(Modifier.size(48.dp).clip(CircleShape).combinedClickable(
                        enabled = canForward, role = Role.Button, onClick = onForward,
                        onLongClickLabel = "Ver histórico da guia", onLongClick = onForwardLongClick,
                    ).alpha(if (canForward) 1f else 0.38f), contentAlignment = Alignment.Center) {
                        Icon(Icons.Filled.ArrowForward, "Avançar página", Modifier.size(22.dp))
                    }
                BrowserToolbarCustomization.Action.HOME ->
                    IconButton(onHome, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Home, "Início do navegador", Modifier.size(22.dp))
                    }
                BrowserToolbarCustomization.Action.TABS ->
                    Surface(
                        onClick = onTabs,
                        modifier = Modifier.size(48.dp).semantics(mergeDescendants = true) {
                            contentDescription = if (tabCount == 1) "Guias, 1 guia aberta"
                                else "Guias, $tabCount guias abertas"
                        },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Surface(
                                modifier = Modifier.size(32.dp),
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.background,
                                contentColor = MaterialTheme.colorScheme.onSurface,
                                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.onSurfaceVariant),
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(
                                        if (tabCount > 99) "99+" else "$tabCount",
                                        // The button label already says how many tabs are open.
                                        modifier = Modifier.clearAndSetSemantics {},
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                BrowserToolbarCustomization.Action.PRIMARY ->
                    IconButton(onAction, modifier = Modifier.size(48.dp)) {
                        val icon = if (home) Icons.Filled.Download else if (loading) Icons.Filled.Close else Icons.Filled.Refresh
                        val label = if (home) "Downloads" else if (loading) "Parar carregamento" else "Atualizar página"
                        Icon(icon, label)
                    }
            }
        }
    }
}
