package com.reivex.browser.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.text.format.Formatter
import com.reivex.browser.downloads.BrowserCaptureSourceEvidence.Source
import com.reivex.browser.ui.components.VexScreenHeader
import java.text.NumberFormat
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserMediaPackageDialog(
    review: BrowserMediaPackagePolicy.Review,
    reviewId: String,
    selectionRevision: Long,
    preselectInitialLinks: Boolean,
    pagingLabel: String?,
    pagingStatus: String?,
    pagingBusy: Boolean,
    exactExistingLinks: Set<String>,
    existingLookupLimited: Boolean,
    presetProfileId: String?,
    presetScopeCurrent: () -> Boolean,
    onLoadMore: () -> Unit,
    onRereadLocalLinks: (() -> Unit)?,
    onDismiss: () -> Unit,
    onConfirm: (List<BrowserMediaPackagePolicy.Candidate>, BrowserMediaPackagePolicy.Action) -> Unit,
) {
    // Preselect independent items, but only the best quality/source of
    // each video: never every rendition and duplicate source at once.
    val preselected = remember(review) {
        BrowserMediaPackagePolicy.preselectedUrls(review.candidates)
    }
    var selected by remember(reviewId, selectionRevision) {
        mutableStateOf<Set<String>>(if (preselectInitialLinks) preselected else emptySet())
    }
    var selectedOnly by remember(reviewId, selectionRevision) { mutableStateOf(false) }
    var nameQuery by remember(reviewId) { mutableStateOf("") }
    var filter by remember(reviewId) { mutableStateOf(BrowserMediaPackagePolicy.Filter.ALL) }
    var sizeFilter by remember(reviewId) { mutableStateOf(BrowserMediaPackagePolicy.SizeFilter.ALL) }
    var captureSource by remember(reviewId) { mutableStateOf<Source?>(null) }
    var sortOrder by remember(reviewId) { mutableStateOf(BrowserPackageAdvancedFilters.Order.DETECTED) }
    var groupByDomain by remember(reviewId) { mutableStateOf(false) }
    var advancedOpen by remember(reviewId) { mutableStateOf(false) }
    var presetsOpen by remember(reviewId, presetProfileId) { mutableStateOf(false) }
    var extensions by remember(reviewId) { mutableStateOf("") }
    var domain by remember(reviewId) { mutableStateOf("") }
    var includeSubdomains by remember(reviewId) { mutableStateOf(false) }
    var minimum by remember(reviewId) { mutableStateOf("") }
    var maximum by remember(reviewId) { mutableStateOf("") }
    var unit by remember(reviewId) { mutableStateOf(BrowserPackageAdvancedFilters.SizeUnit.MB) }
    var mime by remember(reviewId) { mutableStateOf("") }
    var durationMin by remember(reviewId) { mutableStateOf("") }
    var durationMax by remember(reviewId) { mutableStateOf("") }
    var hlsPeakMin by remember(reviewId) { mutableStateOf("") }
    var hlsPeakMax by remember(reviewId) { mutableStateOf("") }
    var hlsFpsMin by remember(reviewId) { mutableStateOf("") }
    var hlsFpsMax by remember(reviewId) { mutableStateOf("") }
    var hlsCodec by remember(reviewId) { mutableStateOf("") }
    val hasHlsDeclarations = remember(review) {
        review.candidates.any { BrowserPackageVideoDeclarations.known(it)?.available == true }
    }
    val hasHlsPeak = remember(review) { review.candidates.any { BrowserPackageAdvancedFilters.knownHlsPeak(it) != null } }
    val advanced = remember(extensions, domain, includeSubdomains, minimum, maximum, unit, mime, durationMin, durationMax,
        captureSource, hlsPeakMin, hlsPeakMax, hlsFpsMin, hlsFpsMax, hlsCodec) {
        BrowserPackageAdvancedFilters.parse(extensions, domain, includeSubdomains, minimum, maximum, unit,
            mime, durationMin, durationMax, source = captureSource, hlsPeakMin = hlsPeakMin, hlsPeakMax = hlsPeakMax,
            hlsFpsMin = hlsFpsMin, hlsFpsMax = hlsFpsMax, hlsCodec = hlsCodec)
    }
    var filterMenu by remember(reviewId) { mutableStateOf(false) }
    // Cache names lazily for visible rows and searches. Typing must not parse
    // all candidate URLs on every keystroke or issue a network request.
    val names = remember(reviewId, selectionRevision) { mutableMapOf<String, String?>() }
    fun displayName(candidate: BrowserMediaPackagePolicy.Candidate): String? {
        if (!names.containsKey(candidate.url)) {
            names[candidate.url] = BrowserMediaPackagePolicy.fileName(candidate)
        }
        return names[candidate.url]
    }
    val filtered = remember(review, filter, nameQuery, sizeFilter, sortOrder, advanced) {
        val base = BrowserMediaPackagePolicy.visible(review.candidates, filter, nameQuery, sizeFilter,
            BrowserMediaPackagePolicy.SortOrder.DETECTED, ::displayName)
        BrowserPackageAdvancedFilters.visible(base, advanced, sortOrder, ::displayName)
    }
    // Filter and order first. Reviewing a subset must never change the queued selection.
    val visible = if (selectedOnly) remember(filtered, selected) {
        BrowserMediaPackagePolicy.selectedProjection(filtered, selected)
    } else filtered
    val domainGroups = remember(visible, groupByDomain) {
        if (groupByDomain) BrowserPackageDomainGrouping.group(visible) else emptyList()
    }
    val filteredSelected = remember(filtered, selected) { filtered.count { it.url in selected } }
    val selectedCandidates = remember(review, selected) {
        BrowserMediaPackagePolicy.selected(review, selected)
    }
    val summary = remember(selectedCandidates) {
        selectedCandidates?.let(BrowserMediaPackagePolicy::summary)
    }
    val context = LocalContext.current
    val renderCandidate: @Composable (BrowserMediaPackagePolicy.Candidate) -> Unit = { candidate ->
        val checked = candidate.url in selected
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).toggleable(
                value = checked, role = Role.Checkbox,
            ) {
                selected = if (checked) selected - candidate.url else selected + candidate.url
            }.padding(vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val icon = when (candidate.format) {
                "video", "hls", "dash" -> Icons.Outlined.Movie
                "audio" -> Icons.Outlined.MusicNote
                "subtitle" -> Icons.Outlined.Subtitles
                "file" -> when (DownloadCategory.from(candidate.mime.orEmpty(),
                    displayName(candidate).orEmpty())) {
                    DownloadCategory.VIDEO -> Icons.Outlined.Movie
                    DownloadCategory.AUDIO -> Icons.Outlined.MusicNote
                    DownloadCategory.IMAGE -> Icons.Outlined.Image
                    DownloadCategory.DOCUMENT -> Icons.Outlined.Description
                    else -> Icons.Outlined.InsertDriveFile
                }
                else -> Icons.Outlined.InsertDriveFile
            }
            Icon(icon, contentDescription = null, modifier = Modifier.size(30.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                val qualityLabel = candidate.quality.takeUnless {
                    it.isBlank() || it == "Qualidade não informada"
                }
                Text(
                    displayName(candidate) ?: qualityLabel?.let { "Vídeo $it" } ?: "Arquivo detectado",
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                // Quality, format and host tell duplicate renditions apart;
                // the file name alone often cannot.
                val formatLabel = when (candidate.format) {
                    "hls" -> "HLS"
                    "dash" -> "DASH"
                    "video" -> "Vídeo"
                    "audio" -> "Áudio"
                    "subtitle" -> "Legenda"
                    else -> "Arquivo"
                }
                val host = runCatching { java.net.URI(candidate.url).host }.getOrNull()
                Text(
                    listOfNotNull(
                        qualityLabel, formatLabel, host,
                        "áudio separado".takeIf { candidate.separateAudio },
                    ).joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    candidate.knownBytes?.let {
                        val formatted = Formatter.formatFileSize(context, it)
                        if (candidate.sizeEstimated) "~$formatted (estimativa)" else formatted
                    } ?: "Tamanho desconhecido",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (candidate.url in exactExistingLinks) {
                    Text("Já registrado neste perfil (mesmo endereço)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary)
                }
                BrowserPackageAdvancedFilters.knownDuration(candidate)
                    ?.takeIf { it <= 31_536_000.0 }?.let { duration ->
                        val display = if (duration < 1) "menos de 1 s"
                            else android.text.format.DateUtils.formatElapsedTime(duration.toLong())
                        Text("Duração indicada: $display", style = MaterialTheme.typography.bodySmall)
                    }
                BrowserPackageAdvancedFilters.knownHlsPeak(candidate)?.let { bits ->
                    val number = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
                        maximumFractionDigits = 3
                    }
                    val kbps = number.format(java.math.BigDecimal.valueOf(bits, 3))
                    Text("Pico declarado no HLS: $kbps kb/s", style = MaterialTheme.typography.bodySmall)
                }
                BrowserPackageVideoDeclarations.known(candidate)?.let { hints ->
                    hints.maximumFrameRateMilliFps?.let { rate ->
                        val formatter = NumberFormat.getNumberInstance(Locale.getDefault()).apply {
                            maximumFractionDigits = 3
                        }
                        val fps = formatter.format(java.math.BigDecimal.valueOf(rate.toLong(), 3))
                        Text("Máximo declarado no HLS: $fps FPS", style = MaterialTheme.typography.bodySmall)
                    }
                    if (hints.codecIds.isNotEmpty()) Text(
                        "Codecs declarados: ${hints.codecIds.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    BrowserPackageAdvancedFilters.captureSource(candidate).portugueseLabel,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Checkbox(checked, onCheckedChange = null)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                contentAlignment = Alignment.TopCenter,
            ) {
                Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                    VexScreenHeader(title = "Download Inteligente", onBack = onDismiss)
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        item(key = "package-controls", contentType = "controls") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Arquivos detectados na página", style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Column(
                                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh,
                                        MaterialTheme.shapes.large).padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        if (selected.size == 1) "1 arquivo selecionado" else "${selected.size} arquivos selecionados",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    val known = summary?.knownBytes?.takeIf { it.signum() > 0 }
                                    val sizeText = if (known != null && known.bitLength() < 63)
                                        "${Formatter.formatFileSize(context, known.toLong())} conhecidos"
                                    else if (known != null) "${NumberFormat.getNumberInstance(Locale.getDefault()).format(known)} bytes conhecidos"
                                    else if (selected.isEmpty()) "Selecione os arquivos que deseja baixar"
                                    else "Nenhum tamanho confirmado"
                                    Text(sizeText, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text("${review.candidates.size} itens compatíveis", style = MaterialTheme.typography.bodySmall)
                                if (preselectInitialLinks && preselected.size < review.candidates.size) {
                                    Text(
                                        "Pré-selecionamos a melhor qualidade de cada vídeo. " +
                                            "As outras qualidades e fontes continuam na lista para marcar se quiser.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (exactExistingLinks.isNotEmpty() || existingLookupLimited) {
                                    val explanation = if (existingLookupLimited)
                                        "A consulta local é limitada aos primeiros ${BrowserPackageDuplicateAdvisory.MAX_LINKS} links."
                                    else "A fila confirma novamente quando você adicionar o pacote."
                                    Text(explanation, style = MaterialTheme.typography.bodySmall)
                                }
                                summary?.let {
                                    val number = NumberFormat.getNumberInstance(Locale.getDefault())
                                    if (it.estimatedSizes > 0) Text("Estimativa: ${number.format(it.estimatedBytes)} bytes em ${it.estimatedSizes} itens")
                                    if (it.unknownSizes > 0) Text("${it.unknownSizes} sem tamanho informado")
                                }
                                if (pagingLabel != null) TextButton(onClick = onLoadMore, enabled = !pagingBusy) {
                                    Text(if (pagingBusy) "Lendo links…" else pagingLabel)
                                }
                                if (onRereadLocalLinks != null) TextButton(
                                    onClick = { onRereadLocalLinks() }, enabled = !pagingBusy,
                                ) { Text("Limpar e reler links da página") }
                                if (pagingStatus != null) Text(pagingStatus, style = MaterialTheme.typography.bodySmall)
                                else if (review.candidatesMayBeTruncated && pagingLabel == null) {
                                    Text("Nem todos os links desta página podem estar na lista.", style = MaterialTheme.typography.bodySmall)
                                }
                                if (review.skipped > 0) Text("${review.skipped} itens incompatíveis ou repetidos foram ignorados.")
                                if (review.candidates.size > 1) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        OutlinedTextField(
                                            value = nameQuery,
                                            onValueChange = { nameQuery = it.take(120) },
                                            modifier = Modifier.weight(1f),
                                            singleLine = true,
                                            label = { Text("Buscar arquivos") },
                                            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                                            shape = MaterialTheme.shapes.extraLarge,
                                        )
                                        Box {
                                            IconButton(onClick = { filterMenu = true }) {
                                                Icon(Icons.Outlined.FilterList, contentDescription = "Filtrar e ordenar")
                                            }
                                            BrowserAuxiliaryMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                                                PackageMenuHeading("Tipo de arquivo")
                                                BrowserMediaPackagePolicy.Filter.entries.forEach { type ->
                                                    PackageMenuOption(type.label, filter == type) {
                                                        filter = type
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
                                                PackageMenuHeading("Origem da captura")
                                                PackageMenuOption("Todas as origens", captureSource == null) {
                                                    captureSource = null
                                                    filterMenu = false
                                                }
                                                Source.entries.forEach { source ->
                                                    PackageMenuOption(source.portugueseLabel, captureSource == source) {
                                                        captureSource = source
                                                        filterMenu = false
                                                    }
                                                }
                                                HorizontalDivider()
                                                DropdownMenuItem(text = { Text("Filtros avançados") }, onClick = {
                                                    filterMenu = false
                                                    advancedOpen = true
                                                })
                                                PackageMenuOption("Agrupar por domínio", groupByDomain) {
                                                    groupByDomain = !groupByDomain
                                                    filterMenu = false
                                                }
                                                if (presetProfileId != null) DropdownMenuItem(text = { Text("Filtros salvos") }, onClick = {
                                                    filterMenu = false
                                                    if (presetScopeCurrent()) presetsOpen = true
                                                })
                                                PackageMenuHeading("Ordenar por")
                                                BrowserPackageAdvancedFilters.Order.entries.forEach { order ->
                                                    if (!hasHlsPeak && order != sortOrder &&
                                                        (order == BrowserPackageAdvancedFilters.Order.HLS_PEAK_HIGH ||
                                                            order == BrowserPackageAdvancedFilters.Order.HLS_PEAK_LOW)) return@forEach
                                                    PackageMenuOption(order.label, sortOrder == order) {
                                                        sortOrder = order
                                                        filterMenu = false
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (selectedOnly) {
                                        TextButton(onClick = { selectedOnly = false }) { Text("Voltar a todos os resultados") }
                                    } else {
                                        TextButton(onClick = { selected = review.candidates.mapTo(linkedSetOf()) { it.url } }) {
                                            Text("Selecionar todos")
                                        }
                                        TextButton(onClick = { selected = emptySet() }) { Text("Desmarcar todos") }
                                        TextButton(enabled = selected.isNotEmpty(), onClick = { selectedOnly = true }) {
                                            Text("Somente selecionados")
                                        }
                                    }
                                }
                                if (review.candidates.size > 1) {
                                    val visibleCount = if (selectedOnly) "${visible.size} selecionados visíveis" else "${visible.size} visíveis"
                                    Text("$visibleCount · ${selected.size - filteredSelected} selecionados fora do filtro",
                                        style = MaterialTheme.typography.bodySmall)
                                    advanced.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (!selectedOnly) TextButton(enabled = filtered.isNotEmpty(), onClick = {
                                            selected = selected + filtered.map { it.url }
                                        }) { Text("Selecionar visíveis") }
                                        if (!selectedOnly) TextButton(
                                            enabled = filtered.isNotEmpty(),
                                            onClick = { selected = BrowserMediaPackagePolicy.invertVisible(selected, filtered) },
                                        ) { Text("Inverter visíveis") }
                                        TextButton(onClick = {
                                            nameQuery = ""; filter = BrowserMediaPackagePolicy.Filter.ALL
                                            sizeFilter = BrowserMediaPackagePolicy.SizeFilter.ALL
                                            extensions = ""; domain = ""; includeSubdomains = false
                                            minimum = ""; maximum = ""; unit = BrowserPackageAdvancedFilters.SizeUnit.MB
                                            mime = ""; durationMin = ""; durationMax = ""
                                            hlsPeakMin = ""; hlsPeakMax = ""
                                            hlsFpsMin = ""; hlsFpsMax = ""; hlsCodec = ""
                                            captureSource = null
                                            sortOrder = BrowserPackageAdvancedFilters.Order.DETECTED
                                        }) { Text("Limpar filtros") }
                                    }
                                }
                                if (review.candidates.isEmpty()) {
                                    Text(if (pagingLabel != null) "Ainda não há links compatíveis na lista."
                                        else "Nenhum link compatível com o pacote.")
                                }
                                else if (visible.isEmpty()) Text(when {
                                    !selectedOnly -> "Nenhum arquivo corresponde aos filtros."
                                    selected.isEmpty() -> "Nenhum arquivo selecionado. Volte a todos os resultados para selecionar arquivos."
                                    else -> "Nenhum arquivo selecionado corresponde aos filtros. Limpe os filtros para ver a seleção."
                                })
                            }
                        }
                        if (groupByDomain) {
                            for (group in domainGroups) {
                                item(key = group.headerKey, contentType = "domain-header") {
                                    Text(
                                        group.host ?: "Domínio não identificado",
                                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp)
                                            .semantics { heading() },
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                items(group.candidates, key = { it.url }, contentType = { "candidate" }) {
                                    renderCandidate(it)
                                }
                            }
                        } else {
                            items(visible, key = { it.url }, contentType = { "candidate" }) { renderCandidate(it) }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    ) {
                        OutlinedButton(
                            onClick = { selectedCandidates?.let { onConfirm(it, BrowserMediaPackagePolicy.Action.ADD_TO_QUEUE) } },
                            enabled = !pagingBusy && selectedCandidates != null,
                            shape = MaterialTheme.shapes.large,
                        ) { Text("Adicionar à fila") }
                        Button(
                            onClick = { selectedCandidates?.let { onConfirm(it, BrowserMediaPackagePolicy.Action.DOWNLOAD_NOW) } },
                            enabled = !pagingBusy && selectedCandidates != null,
                            shape = MaterialTheme.shapes.large,
                        ) { Text("Baixar agora") }
                    }
                }
            }
        }
    }
    if (presetsOpen && presetProfileId != null) BrowserPackageFilterPresetsDialog(
        profileId = presetProfileId,
        currentFilters = BrowserPackageFilterPresetPolicy.fromFilters(filter, sizeFilter, advanced),
        isCurrentScope = presetScopeCurrent,
        onApply = { snapshot ->
            if (presetScopeCurrent()) {
                filter = snapshot.type
                sizeFilter = snapshot.size
                captureSource = snapshot.source
                extensions = snapshot.extensions.sorted().joinToString(", ")
                mime = snapshot.mime.orEmpty()
                unit = BrowserPackageAdvancedFilters.SizeUnit.KB
                minimum = snapshot.sizeText(snapshot.minimumBytes)
                maximum = snapshot.sizeText(snapshot.maximumBytes)
                durationMin = snapshot.durationText(snapshot.minimumDuration)
                durationMax = snapshot.durationText(snapshot.maximumDuration)
                hlsPeakMin = snapshot.peakText(snapshot.minimumPeak)
                hlsPeakMax = snapshot.peakText(snapshot.maximumPeak)
                hlsFpsMin = snapshot.fpsText(snapshot.minimumFps)
                hlsFpsMax = snapshot.fpsText(snapshot.maximumFps)
                hlsCodec = snapshot.codec.orEmpty()
                presetsOpen = false
            }
        },
        onDismiss = { presetsOpen = false },
    )
    if (advancedOpen) BrowserAuxiliaryDialog(
        onDismissRequest = { advancedOpen = false },
        title = { Text("Filtros do pacote") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = extensions, onValueChange = { extensions = it.take(256) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Extensões") }, placeholder = { Text("mp4, apk, pdf") })
                Text("A extensão vem do nome detectado. Um endereço sem extensão não confirma o formato.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = domain, onValueChange = { domain = it.take(253) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Domínio exato") }, placeholder = { Text("exemplo.org") })
                Row(Modifier.fillMaxWidth().toggleable(value = includeSubdomains, role = Role.Checkbox,
                    onValueChange = { includeSubdomains = it }), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = includeSubdomains, onCheckedChange = null)
                    Text("Incluir subdomínios", modifier = Modifier.padding(start = 8.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = minimum, onValueChange = { minimum = it.take(30) },
                        modifier = Modifier.weight(1f), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        label = { Text("Mínimo") })
                    OutlinedTextField(value = maximum, onValueChange = { maximum = it.take(30) },
                        modifier = Modifier.weight(1f), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        label = { Text("Máximo") })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BrowserPackageAdvancedFilters.SizeUnit.entries.forEach { sizeUnit ->
                        FilterChip(selected = unit == sizeUnit, onClick = { unit = sizeUnit },
                            label = { Text(sizeUnit.label) })
                    }
                }
                OutlinedTextField(value = mime, onValueChange = { mime = it.take(80) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Tipo MIME informado") }, placeholder = { Text("video/mp4 ou video/*") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = durationMin, onValueChange = { durationMin = it.take(14) },
                        modifier = Modifier.weight(1f), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        label = { Text("Duração mín. (s)") })
                    OutlinedTextField(value = durationMax, onValueChange = { durationMax = it.take(14) },
                        modifier = Modifier.weight(1f), singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        label = { Text("Duração máx. (s)") })
                }
                if (hasHlsPeak || hlsPeakMin.isNotEmpty() || hlsPeakMax.isNotEmpty()) {
                    Text("Taxa de pico declarada no HLS (kb/s)", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = hlsPeakMin, onValueChange = { hlsPeakMin = it.take(13) },
                            modifier = Modifier.weight(1f), singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            label = { Text("Taxa mín.") })
                        OutlinedTextField(value = hlsPeakMax, onValueChange = { hlsPeakMax = it.take(13) },
                            modifier = Modifier.weight(1f), singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            label = { Text("Taxa máx.") })
                    }
                    Text("Usa apenas o manifesto já lido. Não é a velocidade do download.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (hasHlsDeclarations || hlsFpsMin.isNotEmpty() || hlsFpsMax.isNotEmpty() || hlsCodec.isNotEmpty()) {
                    Text("FPS máximo declarado no HLS", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = hlsFpsMin, onValueChange = { hlsFpsMin = it.take(8) },
                            modifier = Modifier.weight(1f), singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            label = { Text("FPS mín.") })
                        OutlinedTextField(value = hlsFpsMax, onValueChange = { hlsFpsMax = it.take(8) },
                            modifier = Modifier.weight(1f), singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            label = { Text("FPS máx.") })
                    }
                    OutlinedTextField(value = hlsCodec, onValueChange = { hlsCodec = it.take(64) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Codec declarado no HLS") }, placeholder = { Text("avc1 ou mp4a") })
                    Text("Os dados vêm do manifesto; o ReiVex não mede a reprodução.",
                        style = MaterialTheme.typography.bodySmall)
                }
                Text("KB = 1.000 bytes. Os filtros usam só os dados disponíveis. Tamanhos estimados são marcados, e itens sem o dado filtrado ficam fora da lista. A seleção não é alterada.",
                    style = MaterialTheme.typography.bodySmall)
                advanced.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = { advancedOpen = false }) { Text("Concluir") } },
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
