package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal data class BrowserToolbarEditEntry(val id: String, val label: String, val required: Boolean = false)

@Composable
internal fun BrowserToolbarEditDialog(
    entries: List<BrowserToolbarEditEntry>,
    initialOrder: List<String>,
    defaultOrder: List<String>,
    onSave: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var order by remember(initialOrder) { mutableStateOf(initialOrder.toList()) }
    val mandatory = entries.filter { it.required }.map { it.id }.toSet()
    val orderedEntries = order.mapNotNull { id -> entries.firstOrNull { it.id == id } } +
        entries.filterNot { it.id in order }

    fun move(id: String, step: Int) {
        val previous = order.indexOf(id)
        val next = previous + step
        if (previous >= 0 && next in order.indices && id !in mandatory && order[next] !in mandatory) {
            order = order.toMutableList().apply { add(next, removeAt(previous)) }
        }
    }

    VexAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Personalizar barra inferior") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Os botões ocultos continuam acessíveis no menu do navegador.")
                orderedEntries.forEach { item ->
                    val checked = item.id in order
                    val index = order.indexOf(item.id)
                    Column {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = checked, enabled = !item.required, onCheckedChange = { show ->
                                order = if (show) order + item.id else order.filterNot { it == item.id }
                            })
                            Text(item.label, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (checked && !item.required) Row {
                            TextButton(enabled = index > 0 && order[index - 1] !in mandatory,
                                onClick = { move(item.id, -1) }) { Text("Mover antes") }
                            TextButton(enabled = index >= 0 && index < order.lastIndex && order[index + 1] !in mandatory,
                                onClick = { move(item.id, 1) }) { Text("Mover depois") }
                        }
                    }
                }
                TextButton(onClick = { order = defaultOrder.toList() }) { Text("Restaurar padrão") }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(order) }) { Text("Salvar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
