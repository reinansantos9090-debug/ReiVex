package com.reivex.browser.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun BrowserGuideCollectionDialog(
    pages: List<BrowserGuideCollectionPolicy.Page>,
    reviewed: BrowserGuideCollectionPolicy.Review?,
    showingResults: Boolean,
    onReview: (List<String>) -> Unit,
    onBackToSelection: () -> Unit,
    onClose: () -> Unit,
) {
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    val labels = remember(pages) { pages.mapIndexed { index, page ->
        page.origin.tabId to "Guia ${index + 1} · ${page.origin.host}"
    }.toMap() }
    val selectedPages = pages.filter { it.linkCount > 0 && it.origin.tabId in selected }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Links coletados") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    showingResults && reviewed == null ->
                        Text("A seleção mudou ou expirou. Volte para escolher as guias novamente.")
                    showingResults && reviewed != null -> {
                        Text("${reviewed.links.size} links únicos em ${reviewed.pages.size} guias.")
                        Text("São endereços encontrados nas páginas, não arquivos verificados. Nenhum download foi iniciado.",
                            style = MaterialTheme.typography.bodySmall)
                        if (reviewed.pages.any { it.hasMoreAnchors })
                            Text("Algumas guias tinham mais conteúdo que o trecho lido.",
                                style = MaterialTheme.typography.bodySmall)
                        LazyColumn(Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(reviewed.links, key = { it.link.url }) { item ->
                                Column {
                                    Text(item.link.url, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    Text(item.origins.joinToString(" · ") { labels[it.tabId] ?: it.host },
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    pages.isEmpty() ->
                        Text("Abra uma página, toque no menu do navegador e escolha Coletar links desta guia. " +
                            "A coleta é temporária e não reabre nem consulta páginas.")
                    else -> {
                        Text("Selecione guias coletadas para revisar os links em conjunto. A lista fica apenas nesta sessão.",
                            style = MaterialTheme.typography.bodySmall)
                        LazyColumn(Modifier.heightIn(max = 280.dp)) {
                            items(pages, key = { it.origin.tabId }) { page ->
                                val checked = page.origin.tabId in selected
                                Row(
                                    Modifier.fillMaxWidth().toggleable(
                                        value = checked,
                                        enabled = page.linkCount > 0,
                                        role = Role.Checkbox,
                                        onValueChange = {
                                            selected = if (it) selected + page.origin.tabId else selected - page.origin.tabId
                                        },
                                    ).padding(vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = checked, enabled = page.linkCount > 0, onCheckedChange = null)
                                    Column(Modifier.weight(1f)) {
                                        Text(labels.getValue(page.origin.tabId), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Text("${page.linkCount} links" + if (page.hasMoreAnchors) " · leitura parcial" else "",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (showingResults) TextButton(onClick = onBackToSelection) { Text("Voltar") }
            else if (pages.isNotEmpty()) TextButton(
                enabled = selectedPages.isNotEmpty(),
                onClick = { onReview(selectedPages.map { it.origin.tabId }) },
            ) { Text("Revisar") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}
