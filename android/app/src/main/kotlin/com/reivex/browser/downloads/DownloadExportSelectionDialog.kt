package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Local presentation only: no record body, cookies, location, headers or URL are displayed here. */
internal data class DownloadExportChoice(
    val key: String,
    val name: String,
    val status: String,
    val canIncludeLink: Boolean,
)

@Composable
internal fun DownloadExportSelectionDialog(
    choices: List<DownloadExportChoice>,
    selectionLimit: Int,
    onReview: (Set<String>, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var includeLinks by remember { mutableStateOf(false) }
    val selected = choices.filter { it.key in picked }
    val canIncludeAnyLink = selected.any { it.canIncludeLink }
    VexAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Exportar downloads") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Escolha os registros da lista atual para salvar em um arquivo CSV.")
                if (choices.size >= selectionLimit) Text("Para encontrar outros downloads, refine a busca ou os filtros antes de exportar.",
                    style = MaterialTheme.typography.bodySmall)
                if (choices.isEmpty()) Text("Nenhum download para selecionar.")
                else LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    items(choices, key = DownloadExportChoice::key) { item ->
                        val checked = item.key in picked
                        Row(Modifier.fillMaxWidth().toggleable(
                            value = checked,
                            enabled = checked || selected.size < selectionLimit,
                            role = Role.Checkbox,
                            onValueChange = { selectedNow ->
                                picked = if (selectedNow) picked + item.key else picked - item.key
                            },
                        ), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = checked, onCheckedChange = null,
                                enabled = checked || selected.size < selectionLimit)
                            Column {
                                Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(item.status, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Text("${selected.size} de até $selectionLimit selecionados", style = MaterialTheme.typography.bodySmall)
                if (canIncludeAnyLink) {
                    Row(Modifier.fillMaxWidth().toggleable(
                        value = includeLinks, role = Role.Checkbox,
                        onValueChange = { includeLinks = it },
                    ), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = includeLinks, onCheckedChange = null)
                        Text("Incluir links compatíveis")
                    }
                }
                Text("Não inclui credenciais nem pastas do aparelho.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = selected.isNotEmpty(), onClick = {
            onReview(selected.mapTo(linkedSetOf(), DownloadExportChoice::key), includeLinks && canIncludeAnyLink)
        }) { Text("Escolher onde salvar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
