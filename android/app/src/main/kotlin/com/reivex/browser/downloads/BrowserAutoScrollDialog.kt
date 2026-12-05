package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun BrowserAutoScrollDialog(
    currentSpeed: Int,
    speeds: IntRange,
    onStart: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var chosen by remember(currentSpeed, speeds) {
        mutableFloatStateOf(currentSpeed.coerceIn(speeds).toFloat())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rolagem automática") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Velocidade: ${chosen.roundToInt()}",
                    style = MaterialTheme.typography.titleSmall)
                Slider(
                    value = chosen,
                    onValueChange = { chosen = it },
                    valueRange = speeds.first.toFloat()..speeds.last.toFloat(),
                )
                Text("Toque na página ou em Parar para voltar à rolagem manual.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onStart(chosen.roundToInt().coerceIn(speeds)) }) { Text("Iniciar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
