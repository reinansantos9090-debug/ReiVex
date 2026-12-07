package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.runtime.Composable

/**
 * Secondary browser and offline dialogs share the mockups' soft corners, neutral
 * actions, and flat surface. Keep Material's focus, back, IME and touch handling.
 */
@Composable
internal fun BrowserAuxiliaryDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
) {
    VexAlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        title = title,
        text = text,
        dismissButton = dismissButton,
    )
}
