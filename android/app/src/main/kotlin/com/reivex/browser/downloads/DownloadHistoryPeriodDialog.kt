package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexAlertDialog

@Composable
internal fun DownloadHistoryPeriodDialog(
    initialFrom: DownloadHistoryDay,
    initialTo: DownloadHistoryDay,
    onApply: (DownloadHistoryDay, DownloadHistoryDay) -> Unit,
    onClose: () -> Unit,
) {
    var fromText by remember { mutableStateOf(initialFrom.label()) }
    var toText by remember { mutableStateOf(initialTo.label()) }
    var attempted by remember { mutableStateOf(false) }
    val from = DownloadHistoryDay.parse(fromText)
    val to = DownloadHistoryDay.parse(toText)
    val problem = when {
        from == null || to == null -> "Informe duas datas válidas em DD/MM/AAAA."
        from.packed > to.packed -> "A data final não pode vir antes da inicial."
        else -> null
    }
    VexAlertDialog(
        onDismissRequest = onClose,
        title = { Text("Período personalizado") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("As datas inicial e final são inclusivas e seguem o fuso horário do aparelho.")
                OutlinedTextField(fromText, { fromText = it.take(10) }, label = { Text("De (DD/MM/AAAA)") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, isError = attempted && from == null)
                OutlinedTextField(toText, { toText = it.take(10) }, label = { Text("Até (DD/MM/AAAA)") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, isError = attempted && problem != null)
                if (attempted && problem != null) Text(problem, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(onClick = {
            attempted = true
            if (problem == null && from != null && to != null) onApply(from, to)
        }) { Text("Aplicar") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancelar") } },
    )
}
