package com.reivex.browser.downloads

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DownloadBatchScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val prefs = remember(app) { ReiVexPreferences(app) }

    // URLs may be signed. Never put the transient draft or review into saved instance state.
    var text by remember { mutableStateOf("") }
    var review by remember { mutableStateOf<DownloadBatchReview?>(null) }
    var result by remember { mutableStateOf<DownloadBatchReport?>(null) }
    var destination by remember { mutableStateOf("") }
    var folderName by remember { mutableStateOf("") }
    var destinationReady by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    // Only this instance can accept the camera result; a recreated screen has no pending capture.
    var qrDraftSnapshot by remember { mutableStateOf<String?>(null) }
    var numberedTemplateOpen by remember { mutableStateOf(false) }
    var numberedDraft by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var excludedLines by remember { mutableStateOf(emptySet<Int>()) }
    var startAt by remember { mutableStateOf(0L) }
    var highPriority by remember { mutableStateOf(false) }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val batchQrCapture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        val snapshot = qrDraftSnapshot
        qrDraftSnapshot = null
        if (bitmap == null) return@rememberLauncherForActivityResult
        if (snapshot == null || text != snapshot || reading || submitting ||
            review != null || result != null || numberedTemplateOpen) {
            bitmap.recycle()
            return@rememberLauncherForActivityResult
        }
        reading = true
        scope.launch {
            try {
                val imported = withContext(Dispatchers.Default) {
                    appendDownloadBatchQr(snapshot, BrowserQrReaderPolicy.decodeQr(bitmap))
                }
                if (text != snapshot || review != null || result != null || numberedTemplateOpen) return@launch
                when (imported) {
                    is DownloadBatchQrResult.Appended -> {
                        text = imported.draft
                        numberedDraft = false
                    }
                    DownloadBatchQrResult.Invalid -> error = "O QR code não contém um único endereço HTTPS válido."
                    DownloadBatchQrResult.Duplicate -> error = "Este link já está na lista."
                    DownloadBatchQrResult.OverLimit -> error = "A lista está no limite de texto ou de links."
                }
            } finally {
                reading = false
            }
        }.invokeOnCompletion {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }
    val batchFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            reading = true
            error = ""
            try {
                val imported = withContext(Dispatchers.IO) {
                    val resolver = app.contentResolver
                    val name = try {
                        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                            null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                    } catch (_: UnsupportedOperationException) {
                        null
                    }
                    val csv = resolver.getType(uri) in setOf("text/csv", "application/csv", "text/comma-separated-values") ||
                        name.orEmpty().endsWith(".csv", ignoreCase = true)
                    resolver.openInputStream(uri)?.use { reviewDownloadBatchFile(it, csv) }
                        ?: throw IllegalArgumentException()
                }
                if (imported.overLimit) {
                    error = "O arquivo contém mais de ${DOWNLOAD_BATCH_IMPORT_MAX_LINKS} linhas preenchidas."
                } else {
                    excludedLines = emptySet()
                    numberedDraft = false
                    review = imported
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível ler o arquivo. Escolha um TXT ou CSV em UTF-8 de até 1 MiB."
            } finally {
                reading = false
            }
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            reading = true
            error = ""
            try {
                val label = withContext(Dispatchers.IO) {
                    persistDownloadTree(app, uri)
                    downloadTreeName(app, uri.toString()).orEmpty()
                }
                destination = uri.toString()
                folderName = label
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível usar essa pasta. Escolha uma pasta gravável."
            } finally {
                reading = false
            }
        }
    }

    LaunchedEffect(prefs) {
        try {
            val configured = prefs.getPreference(DOWNLOAD_DEFAULT_DESTINATION, "")
            val label = withContext(Dispatchers.IO) { downloadTreeName(app, configured).orEmpty() }
            destination = configured
            folderName = label
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Não foi possível carregar a pasta configurada. Você pode escolher outra."
        } finally {
            destinationReady = true
        }
    }

    fun goBack() {
        if (submitting || reading) return
        error = ""
        if (numberedTemplateOpen) numberedTemplateOpen = false
        else if (result == null && review != null) review = null else onBack()
    }

    fun pickStart() {
        val time = java.util.Calendar.getInstance().apply {
            if (startAt > System.currentTimeMillis()) timeInMillis = startAt
        }
        android.app.DatePickerDialog(context, { _, year, month, day ->
            android.app.TimePickerDialog(context, { _, hour, minute ->
                time.set(year, month, day, hour, minute, 0)
                time.set(java.util.Calendar.MILLISECOND, 0)
                if (isValidBatchStart(time.timeInMillis, System.currentTimeMillis())) {
                    startAt = time.timeInMillis
                    error = ""
                } else error = "Escolha um horário futuro."
            }, time.get(java.util.Calendar.HOUR_OF_DAY), time.get(java.util.Calendar.MINUTE),
                android.text.format.DateFormat.is24HourFormat(context)).show()
        }, time.get(java.util.Calendar.YEAR), time.get(java.util.Calendar.MONTH),
            time.get(java.util.Calendar.DAY_OF_MONTH)).apply {
            datePicker.minDate = System.currentTimeMillis()
        }.show()
    }

    fun confirm() {
        val selected = review?.selectedLinks(excludedLines).orEmpty()
        if (submitting || reading || !destinationReady || selected.isEmpty() || result != null) return
        val plannedStart = startAt
        if (!isValidBatchStart(plannedStart, System.currentTimeMillis())) {
            error = "O horário do lote já passou. Escolha um novo horário ou limpe o agendamento."
            return
        }
        val plannedPriority = highPriority
        submitting = true
        error = ""
        val folder = destination
        scope.launch {
            try {
                // Once explicitly confirmed, finish the bounded local queue write even if
                // this screen is removed during it. The existing scheduler owns transfers.
                val report = withContext(NonCancellable + Dispatchers.IO) {
                    require(folder.isBlank() || selectedDownloadTree(app, folder) != null)
                    val store = DownloadStore(app)
                    val outcomes = submitDownloadBatch(
                        links = selected,
                        enqueue = { link ->
                            val headers = downloadProfileHeaders(store.profile(link.url))
                            val fileName = DownloadIdentity.suggestedName("", link.url, "", headers["Referer"].orEmpty())
                            store.enqueue(
                                url = link.url,
                                name = fileName,
                                destination = folder,
                                expectedHash = "",
                                hashType = "SHA-256",
                                headers = headers,
                                automaticName = true,
                                initialQueueStart = plannedStart,
                                initialHighPriority = plannedPriority,
                                preserveExisting = true,
                            )
                        },
                        schedule = { DownloadScheduling.schedule(app, userInitiated = plannedStart == 0L, ensureSuccessor = true) },
                    )
                    if (outcomes.accepted > 0) DownloadSnapshots.refresh(app)
                    outcomes
                }
                text = ""
                numberedDraft = false
                review = null
                result = report
                if (report.accepted > 0 && Build.VERSION.SDK_INT >= 33 &&
                    app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalArgumentException) {
                error = "A pasta não tem mais permissão. Escolha outra antes de confirmar."
            } catch (_: Exception) {
                error = "Não foi possível acessar a fila. Confira os downloads antes de tentar novamente."
            } finally {
                submitting = false
            }
        }
    }

    BackHandler(onBack = ::goBack)
    val reviewed = review
    val selection = remember(reviewed, excludedLines) { reviewed?.selectedLinks(excludedLines).orEmpty() }
    // Filters belong to the current in-memory draft, never to saved instance state.
    var hostSearch by remember(reviewed) { mutableStateOf("") }
    var categoryFilter by remember(reviewed) { mutableStateOf<DownloadCategory?>(null) }
    var categoryMenu by remember(reviewed) { mutableStateOf(false) }
    val visibleLinks = remember(reviewed, hostSearch, categoryFilter) {
        reviewed?.visibleLinks(hostSearch, categoryFilter).orEmpty()
    }
    val visibleSelected = remember(visibleLinks, excludedLines) { visibleLinks.count { it.line !in excludedLines } }
    val hiddenSelected = selection.size - visibleSelected
    val finished = result
    if (numberedTemplateOpen) {
        DownloadNumberedTemplateDialog(
            replacesDraft = text.isNotBlank(),
            onReview = { generated ->
                numberedTemplateOpen = false
                text = generated.text
                numberedDraft = true
                review = generated.review
                excludedLines = emptySet()
                error = ""
            },
            onClose = { numberedTemplateOpen = false },
        )
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        VexScreenHeader(
            title = "Downloads em lote",
            subtitle = when {
                finished != null -> "Resultado"
                reviewed != null -> "Revise antes de adicionar"
                else -> "Cole links ou importe um arquivo"
            },
            onBack = if (submitting || reading) null else ::goBack,
        )
        if (reading || submitting) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (error.isNotBlank()) item {
                Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            when {
                finished != null -> {
                    item {
                        VexSectionLabel(
                            "Resultado da importação",
                            if (finished.accepted == 0) "Nenhum link foi aceito pelo gerenciador."
                            else "Links aceitos: " + finished.accepted +
                                ". Inclui arquivos que já estavam no gerenciador.",
                        )
                    }
                    if (finished.failedLines.isNotEmpty()) item {
                        Text("Não foi possível adicionar as linhas: " + finished.failedLines.joinToString() + ".",
                            color = MaterialTheme.colorScheme.error)
                    }
                    if (finished.schedulingFailure) item {
                        Text(
                            "Os itens aceitos foram registrados, mas não foi possível iniciar o agendamento. Abra Downloads para conferir a fila.",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                reviewed == null -> {
                    item {
                        VexSectionLabel("Lista de links", "Um endereço HTTP ou HTTPS por linha. Até ${DOWNLOAD_BATCH_MAX_LINKS} linhas preenchidas.")
                    }
                    item {
                        OutlinedTextField(
                            value = text,
                            onValueChange = {
                                if (it.length <= DOWNLOAD_BATCH_MAX_TEXT) {
                                    text = it
                                    numberedDraft = false
                                    error = ""
                                } else error = "O texto excede o limite. Cole trechos menores."
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Endereços") },
                            placeholder = { Text("https://exemplo.com/arquivo.zip") },
                            minLines = 4,
                            maxLines = 8,
                            enabled = !reading,
                        )
                    }
                    item {
                        TextButton(
                            onClick = {
                                focus.clearFocus()
                                try {
                                    batchFilePicker.launch(arrayOf("text/plain", "text/csv", "application/csv", "text/comma-separated-values"))
                                } catch (_: android.content.ActivityNotFoundException) {
                                    error = "O seletor de arquivos do Android não está disponível."
                                }
                            },
                            enabled = !reading,
                        ) { Text("Abrir TXT ou CSV") }
                        TextButton(onClick = {
                            if (qrDraftSnapshot != null || reading || submitting) return@TextButton
                            focus.clearFocus()
                            error = ""
                            qrDraftSnapshot = text
                            try {
                                batchQrCapture.launch(null)
                            } catch (_: Exception) {
                                qrDraftSnapshot = null
                                error = "Não foi possível abrir a câmera para ler o QR code."
                            }
                        }, enabled = qrDraftSnapshot == null && !reading && !submitting) {
                            Text("Ler link por QR code")
                        }
                        Text("O QR code só acrescenta um endereço HTTPS editável à lista.",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    item {
                        TextButton(onClick = {
                            focus.clearFocus()
                            numberedTemplateOpen = true
                        }, enabled = !reading && !submitting) { Text("Gerar links numerados") }
                    }
                    item {
                        Text(
                            "TXT ou CSV abre a revisão de até ${DOWNLOAD_BATCH_IMPORT_MAX_LINKS} linhas. Nada será baixado antes da confirmação.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MetalinkImportControl(
                            enabled = !reading && !submitting && destinationReady,
                            destination = destination,
                            destinationLabel = if (destination.isBlank()) "Downloads/ReiVex" else folderName,
                            onPickDestination = {
                                try {
                                    folderPicker.launch(selectedDownloadTree(app, destination))
                                } catch (_: android.content.ActivityNotFoundException) {
                                    error = "O seletor de pastas do Android não está disponível."
                                }
                            },
                            onBusy = { reading = it },
                            onImported = { report ->
                                result = report
                                if (report.accepted > 0 && Build.VERSION.SDK_INT >= 33 &&
                                    app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                ) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            },
                            onError = { error = it },
                        )
                    }
                }
                else -> {
                    item {
                        VexSectionLabel(
                            "Destino",
                            if (destination.isBlank()) "Downloads/ReiVex"
                            else folderName.ifBlank { "Pasta configurada" },
                        )
                    }
                    item {
                        TextButton(
                            onClick = {
                                try {
                                    folderPicker.launch(selectedDownloadTree(app, destination))
                                } catch (_: android.content.ActivityNotFoundException) {
                                    error = "O seletor de pastas do Android não está disponível."
                                }
                            },
                            enabled = !submitting && !reading && destinationReady,
                        ) { Icon(Icons.Filled.FolderOpen, null, Modifier.padding(end = 8.dp)); Text("Escolher pasta") }
                        if (destination.isNotBlank()) TextButton(
                            onClick = { destination = ""; folderName = ""; error = "" },
                            enabled = !submitting && !reading && destinationReady,
                        ) { Text("Usar Downloads/ReiVex neste lote") }
                    }
                    if (reviewed.links.isNotEmpty()) item {
                        VexSectionLabel("Opções do lote", "O horário e a prioridade valem apenas para novos itens.",
                            Modifier.padding(top = 12.dp))
                        val whenLabel = if (startAt == 0L) "Sem horário marcado" else {
                            val date = java.util.Date(startAt)
                            "${android.text.format.DateFormat.getMediumDateFormat(context).format(date)} às " +
                                android.text.format.DateFormat.getTimeFormat(context).format(date)
                        }
                        Text(whenLabel, modifier = Modifier.padding(top = 8.dp),
                            style = MaterialTheme.typography.bodyMedium)
                        TextButton(onClick = ::pickStart, enabled = !submitting && !reading) {
                            Text(if (startAt == 0L) "Agendar início" else "Mudar horário")
                        }
                        if (startAt > 0L) TextButton(onClick = { startAt = 0L; error = "" },
                            enabled = !submitting && !reading) { Text("Limpar horário") }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                value = highPriority, enabled = !submitting && !reading,
                                role = Role.Checkbox, onValueChange = { highPriority = it },
                            ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = highPriority, onCheckedChange = null)
                            Text("Prioridade alta")
                        }
                    }
                    item {
                        VexSectionLabel(
                            "Links selecionados: ${selection.size} de ${reviewed.links.size}",
                            if (reviewed.issues.isEmpty()) null else "As linhas rejeitadas não serão adicionadas.",
                            Modifier.padding(top = 12.dp),
                        )
                        if (reviewed.links.size > 1) {
                            OutlinedTextField(
                                value = hostSearch,
                                onValueChange = { hostSearch = it.take(253) },
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Filtrar por domínio") },
                                singleLine = true, enabled = !submitting && !reading,
                            )
                            Box {
                                TextButton(onClick = { categoryMenu = true }, enabled = !submitting && !reading) {
                                    Text("Tipo: " + (categoryFilter?.label ?: "Todos os tipos"))
                                }
                                DropdownMenu(expanded = categoryMenu, onDismissRequest = { categoryMenu = false }) {
                                    DropdownMenuItem(text = { Text("Todos os tipos") }, onClick = {
                                        categoryFilter = null
                                        categoryMenu = false
                                    })
                                    DownloadCategory.entries.forEach { category ->
                                        DropdownMenuItem(text = { Text(category.label) }, onClick = {
                                            categoryFilter = category
                                            categoryMenu = false
                                        })
                                    }
                                }
                            }
                            if (hostSearch.isNotBlank() || categoryFilter != null) {
                                Text(
                                    "Visíveis: ${visibleLinks.size}. Selecionados visíveis: $visibleSelected." +
                                        if (hiddenSelected > 0) " Selecionados fora do filtro: $hiddenSelected." else "",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                if (hiddenSelected > 0) Text("Os links fora do filtro também serão adicionados.",
                                    style = MaterialTheme.typography.bodySmall)
                                if (visibleLinks.isEmpty()) Text("Nenhum link corresponde aos filtros.",
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                            TextButton(
                                onClick = { excludedLines = invertVisibleBatchSelection(excludedLines, visibleLinks) },
                                enabled = visibleLinks.isNotEmpty() && !submitting && !reading,
                            ) { Text("Inverter seleção visível") }
                            TextButton(
                                onClick = {
                                    excludedLines = if (excludedLines.isEmpty())
                                        reviewed.links.map { it.line }.toSet() else emptySet()
                                },
                                enabled = !submitting && !reading,
                            ) { Text(if (excludedLines.isEmpty()) "Desmarcar todos do lote" else "Selecionar todos do lote") }
                        }
                    }
                    items(visibleLinks, key = { it.line }) { link ->
                        val included = link.line !in excludedLines
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                                value = included, enabled = !submitting && !reading, role = Role.Checkbox,
                                onValueChange = { checked ->
                                    excludedLines = if (checked) excludedLines - link.line else excludedLines + link.line
                                },
                            ),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = included, onCheckedChange = null)
                            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                                Text("Linha ${link.line} • ${link.host}", maxLines = 2,
                                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                                Text(link.category.label, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                // Manual links can carry signed tokens; only generated drafts have
                                // already excluded query, fragment and URL userinfo.
                                if (numberedDraft) Text(link.url, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (reviewed.issues.isNotEmpty()) {
                        item { VexSectionLabel("Linhas rejeitadas") }
                        items(reviewed.issues.entries.toList(), key = { "rejected-" + it.key }) { (line, issue) ->
                            val reason = when (issue) {
                                DownloadBatchIssue.INVALID_LINK -> "Endereço HTTP/HTTPS inválido"
                                DownloadBatchIssue.DUPLICATE -> "Repetido neste lote"
                                DownloadBatchIssue.URL_TOO_LONG -> "Endereço longo demais"
                            }
                            Text("Linha " + line + ": " + reason,
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        Button(
            onClick = {
                when {
                    finished != null -> onBack()
                    reviewed != null -> confirm()
                    else -> {
                        focus.clearFocus()
                        error = ""
                        val draft = text
                        reading = true
                        scope.launch {
                            try {
                                val candidate = withContext(Dispatchers.Default) { reviewDownloadBatch(draft) }
                                if (candidate.overLimit) error = "Para colar, use até ${DOWNLOAD_BATCH_MAX_LINKS} linhas. Para lotes maiores, importe um arquivo."
                                else {
                                    excludedLines = emptySet()
                                    review = candidate
                                }
                            } finally {
                                reading = false
                            }
                        }
                    }
                }
            },
            enabled = !reading && !submitting && when {
                finished != null -> true
                reviewed != null -> selection.isNotEmpty() && destinationReady
                else -> text.isNotBlank()
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                when {
                    finished != null -> "Voltar"
                    submitting -> "Adicionando…"
                    reviewed != null && startAt > 0L -> "Confirmar agendamento"
                    reviewed != null -> "Confirmar e adicionar"
                    else -> "Revisar lote"
                },
            )
        }
    }
}
