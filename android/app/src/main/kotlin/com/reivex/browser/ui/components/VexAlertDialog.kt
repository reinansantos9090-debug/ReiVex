package com.reivex.browser.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.reivex.browser.ui.theme.LocalReiVexLegacyBrowserChrome
import com.reivex.browser.ui.theme.LocalReiVexSealBrowserChrome
import com.reivex.browser.ui.theme.LocalReiVexOriginalPlayerChrome

/** Shared styling for app-owned dialogs. Existing callers own focus, dismissal and effects. */
@Composable
internal fun VexAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = if (LocalReiVexLegacyBrowserChrome.current)
        RoundedCornerShape(20.dp) else MaterialTheme.shapes.extraLarge,
    containerColor: Color = if (LocalReiVexLegacyBrowserChrome.current || LocalReiVexOriginalPlayerChrome.current || LocalReiVexSealBrowserChrome.current)
        MaterialTheme.colorScheme.surfaceContainerHigh else AlertDialogDefaults.containerColor,
    iconContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    titleContentColor: Color = MaterialTheme.colorScheme.onSurface,
    textContentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    tonalElevation: Dp = if (LocalReiVexLegacyBrowserChrome.current || LocalReiVexOriginalPlayerChrome.current || LocalReiVexSealBrowserChrome.current)
        0.dp else AlertDialogDefaults.TonalElevation,
    properties: DialogProperties = DialogProperties(),
) = AlertDialog(
    onDismissRequest = onDismissRequest,
    confirmButton = confirmButton,
    modifier = modifier,
    dismissButton = dismissButton,
    icon = icon,
    title = title,
    text = text,
    shape = shape,
    containerColor = containerColor,
    iconContentColor = iconContentColor,
    titleContentColor = titleContentColor,
    textContentColor = textContentColor,
    tonalElevation = tonalElevation,
    properties = properties,
)
