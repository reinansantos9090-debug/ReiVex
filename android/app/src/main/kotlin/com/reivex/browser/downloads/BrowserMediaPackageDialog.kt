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
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserMediaPackageDialog(
    review: BrowserMediaPackagePolicy.Review,
    reviewId: String,
    pagingLabel: String?,
    pagingStatus: String?,
    pagingBusy: Boolean,
    onLoadMore: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (List<BrowserMediaPackagePolicy.Candidate>, BrowserMediaPackagePolicy.Action) -> Unit,
) {
    var selected by remember(reviewId) {
        mutableStateOf<Set<String>>(review.candidates.mapTo(linkedSetOf()) { it.url })
    }
    var nameQuery by remember(reviewId) { mutableStateOf("") }
    var filter by remember(reviewId) { mutableStateOf(BrowserMediaPackagePolicy.Filter.ALL) }
    var sizeFilter by remember(reviewId) { mutableStateOf(BrowserMediaPackagePolicy.SizeFilter.ALL) }
    var resolution by remember(reviewId) { mutableStateOf(BrowserMediaPackagePolicy.ResolutionFilter.ALL) }
    var duration by remember(reviewId) { mutableStateOf(BrowserMediaPackagePolicy.DurationFilter.ALL) }
    var sortOrder by remember(reviewId) { mutableStateOf(BrowserMediaPackagePolicy.SortOrder.DETECTED) }
    var filterMenu by remember(reviewId) { mutableStateOf(false) }
    // Cache names lazily for visible rows and searches. Typing must not parse
    // all candidate URLs on every keystroke or issue a network request.
    val names = remember(reviewId) { mutableMapOf<String, String?>() }
    fun displayName(candidate: BrowserMediaPackagePolicy.Candidate): String? {
        if (!names.containsKey(candidate.url)) {
            names[candidate.url] = DownloadResourceIdentity.bestName(null, candidate.url, null)
        }
        return names[candidate.url]
    }
    val hasVideoResolution = remember(review) { review.candidates.any { it.reportedVideoHeight != null } }
    val hasObservedDuration = remember(review) { review.candidates.any { it.observedDurationSeconds != null } }
    val visible = remember(review, filter, nameQuery, sizeFilter, sortOrder, resolution, duration) {
        BrowserMediaPackagePolicy.visible(review.candidates, filter, nameQuery, sizeFilter, sortOrder,
            resolutionFilter = resolution, durationFilter = duration, displayName = ::displayName)
    }
    val selectedCandidates = remember(review, selected) {
        BrowserMediaPackagePolicy.selected(review, selected)
    }
    val summary = remember(selectedCandidates) {
        selectedCandidates?.let(BrowserMediaPackagePolicy::summary)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pacote de downloads") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${review.candidates.size} itens compatíveis · ${selected.size} selecionados")
                summary?.let {
                    Text("Total estimado: ${NumberFormat.getNumberInstance(Locale.getDefault()).format(it.knownBytes)} bytes · ${it.unknownSizes} sem estimativa")
                    Text(
                        "No carregamento da página: ${it.observedResponses} com resposta observada · " +
                            "${it.unverifiedResponses} sem confirmação",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (pagingLabel != null) TextButton(onClick = onLoadMore, enabled = !pagingBusy) {
                    Text(if (pagingBusy) "Lendo links…" else pagingLabel)
                }
                if (pagingStatus != null) Text(pagingStatus, style = MaterialTheme.typography.bodySmall)
                else if (review.candidatesMayBeTruncated && pagingLabel == null) {
                    Text("Nem todos os links desta página podem estar na lista.", style = MaterialTheme.typography.bodySmall)
                }
                if (review.skipped > 0) Text("${review.skipped} itens incompatíveis ou repetidos foram ignorados.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { selected = review.candidates.mapTo(linkedSetOf()) { it.url } }) {
                        Text("Selecionar todos")
                    }
                    TextButton(onClick = { selected = emptySet() }) { Text("Desmarcar todos") }
                }
                if (review.candidates.size > 1) {
                    OutlinedTextField(value = nameQuery,
                        onValueChange = { nameQuery = it.take(120) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Buscar pelo nome") })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box {
                            TextButton(onClick = { filterMenu = true }) { Text("Filtrar e ordenar") }
                            DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                                PackageMenuHeading("Tipo de arquivo")
                                BrowserMediaPackagePolicy.Filter.entries.forEach { type ->
                                    PackageMenuOption(type.label, filter == type) {
                                        filter = type
                                        if (type != BrowserMediaPackagePolicy.Filter.VIDEO) {
                                            resolution = BrowserMediaPackagePolicy.ResolutionFilter.ALL
                                            duration = BrowserMediaPackagePolicy.DurationFilter.ALL
                                        }
                                        filterMenu = false
                                    }
                                }
                                HorizontalDivider()
                                PackageMenuHeading("Tamanho")
                                BrowserMediaPackagePolicy.SizeFilter.entries.forEach { size ->
                                    PackageMenuOption(size.label, sizeFilter == size) {
                                        sizeFilter = size
                                        filterMenu = false
                                    }
                                }
                                HorizontalDivider()
                                if (hasVideoResolution) {
                                    PackageMenuHeading("Resolução informada do vídeo")
                                    BrowserMediaPackagePolicy.ResolutionFilter.entries.forEach { option ->
                                        PackageMenuOption(option.label, resolution == option) {
                                            resolution = option
                                            // A minimum resolution never applies to audio, files or captions.
                                            if (option != BrowserMediaPackagePolicy.ResolutionFilter.ALL &&
                                                filter != BrowserMediaPackagePolicy.Filter.VIDEO) {
                                                filter = BrowserMediaPackagePolicy.Filter.VIDEO
                                            }
                                            filterMenu = false
                                        }
                                    }
                                    HorizontalDivider()
                                }
                                if (hasObservedDuration) {
                                    PackageMenuHeading("Duração observada no player")
                                    BrowserMediaPackagePolicy.DurationFilter.entries.forEach { option ->
                                        PackageMenuOption(option.label, duration == option) {
                                            duration = option
                                            if (option != BrowserMediaPackagePolicy.DurationFilter.ALL)
                                                filter = BrowserMediaPackagePolicy.Filter.VIDEO
                                            filterMenu = false
                                        }
                                    }
                                    HorizontalDivider()
                                }
                                PackageMenuHeading("Ordenar por")
                                BrowserMediaPackagePolicy.SortOrder.entries.filter {
                                    (hasVideoResolution || it != BrowserMediaPackagePolicy.SortOrder.RESOLUTION_DESCENDING) &&
                                        (hasObservedDuration || it != BrowserMediaPackagePolicy.SortOrder.DURATION_DESCENDING)
                                }.forEach { order ->
                                    PackageMenuOption(order.label, sortOrder == order) {
                                        sortOrder = order
                                        filterMenu = false
                                    }
                                }
                            }
                        }
                        TextButton(
                            enabled = visible.isNotEmpty(),
                            onClick = { selected = BrowserMediaPackagePolicy.invertVisible(selected, visible) },
                        ) { Text("Inverter visíveis") }
                    }
                }
                if (review.candidates.isEmpty()) Text("Nenhum link compatível com o pacote.")
                else if (visible.isEmpty()) Text("Nenhum arquivo corresponde aos filtros.")
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(visible, key = { it.url }) { candidate ->
                        val checked = candidate.url in selected
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(
                                value = checked, role = Role.Checkbox,
                            ) {
                                selected = if (checked) selected - candidate.url else selected + candidate.url
                            },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked, onCheckedChange = null)
                            Column(Modifier.padding(start = 10.dp)) {
                                Text(
                                    displayName(candidate) ?: "Arquivo detectado",
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    (candidate.knownBytes?.let { "~$it bytes" } ?: "Sem estimativa") +
                                        (candidate.reportedVideoHeight?.let { " · ${it}p informado" } ?: "") +
                                        (candidate.observedDurationSeconds?.let { " · ${it / 60} min ${it % 60} s (player)" } ?: ""),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (candidate.observedResponse) {
                                    Text("Resposta observada nesta página", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(
                    onClick = { selectedCandidates?.let { onConfirm(it, BrowserMediaPackagePolicy.Action.ADD_TO_QUEUE) } },
                    enabled = !pagingBusy && selectedCandidates != null,
                ) { Text("Adicionar à fila (${selected.size})") }
                TextButton(
                    onClick = { selectedCandidates?.let { onConfirm(it, BrowserMediaPackagePolicy.Action.DOWNLOAD_NOW) } },
                    enabled = !pagingBusy && selectedCandidates != null,
                ) { Text("Baixar agora") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}


@Composable
private fun PackageMenuHeading(label: String) {
    Text(
        label,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
        style = MaterialTheme.typography.labelMedium,
    )
}

@Composable
private fun PackageMenuOption(label: String, active: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        leadingIcon = { RadioButton(selected = active, onClick = null) },
        modifier = Modifier.semantics {
            selected = active
            role = Role.RadioButton
        },
    )
}
