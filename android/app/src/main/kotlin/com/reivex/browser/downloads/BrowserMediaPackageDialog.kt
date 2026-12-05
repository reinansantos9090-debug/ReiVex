package com.reivex.browser.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun BrowserMediaPackageDialog(
    review: BrowserMediaPackagePolicy.Review,
    onDismiss: () -> Unit,
    onConfirm: (List<BrowserMediaPackagePolicy.Candidate>) -> Unit,
) {
    var selected by remember(review) { mutableStateOf(emptySet<String>()) }
    val selectedCandidates = remember(review, selected) {
        BrowserMediaPackagePolicy.selected(review, selected)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Adicionar pacote à fila") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Escolha até ${BrowserMediaPackagePolicy.MAX_ITEMS} downloads. O pacote ficará retido. Para iniciar, libere-o em Fila.")
                if (review.skipped > 0) Text("${review.skipped} links ficaram fora da seleção.")
                if (review.candidates.isEmpty()) Text("Nenhum link compatível com o pacote.")
                if (selected.isNotEmpty() && selectedCandidates == null) Text("Os tamanhos conhecidos somam mais de 8 GiB. Remova um item.")
                LazyColumn(Modifier.heightIn(max = 350.dp)) {
                    items(review.candidates, key = { it.url }) { candidate ->
                        val checked = candidate.url in selected
                        val canSelect = checked || selected.size < BrowserMediaPackagePolicy.MAX_ITEMS
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(
                                value = checked, enabled = canSelect, role = Role.Checkbox,
                            ) {
                                selected = if (checked) selected - candidate.url else selected + candidate.url
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked, onCheckedChange = null, enabled = canSelect)
                            Column(Modifier.padding(start = 10.dp)) {
                                Text(DownloadResourceIdentity.bestName(null, candidate.url, null)
                                    ?: "Arquivo detectado",
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(candidate.format.uppercase(), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { selectedCandidates?.let(onConfirm) }, enabled = selectedCandidates != null) {
                Text("Adicionar pacote (${selected.size})")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
