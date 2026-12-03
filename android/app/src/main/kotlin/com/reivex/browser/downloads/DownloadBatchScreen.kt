package com.reivex.browser.downloads

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.Modifier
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
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val txtPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            reading = true
            error = ""
            try {
                text = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.use(::readDownloadBatchText)
                        ?: throw IllegalArgumentException()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Não foi possível ler o arquivo. Escolha um TXT em UTF-8 de até 96 KiB."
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
        if (result == null && review != null) review = null else onBack()
    }

    fun confirm() {
        val batch = review ?: return
        if (submitting || reading || !destinationReady || batch.links.isEmpty() || result != null) return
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
                        links = batch.links,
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
                            )
                        },
                        schedule = { DownloadScheduling.schedule(app) },
                    )
                    if (outcomes.accepted > 0) DownloadSnapshots.refresh(app)
                    outcomes
                }
                text = ""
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
    val finished = result
    Column(Modifier.fillMaxSize().imePadding()) {
        VexScreenHeader(
            title = "Downloads em lote",
            subtitle = when {
                finished != null -> "Resultado"
                reviewed != null -> "Revise antes de adicionar"
                else -> "Cole links ou importe um TXT"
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
                        VexSectionLabel("Lista de links", "Um endereço HTTP ou HTTPS por linha. Até 50 linhas preenchidas.")
                    }
                    item {
                        OutlinedTextField(
                            value = text,
                            onValueChange = {
                                if (it.length <= DOWNLOAD_BATCH_MAX_TEXT) {
                                    text = it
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
                        OutlinedButton(
                            onClick = {
                                focus.clearFocus()
                                try {
                                    txtPicker.launch(arrayOf("text/plain"))
                                } catch (_: android.content.ActivityNotFoundException) {
                                    error = "O seletor de arquivos do Android não está disponível."
                                }
                            },
                            enabled = !reading,
                        ) { Text("Abrir TXT") }
                    }
                    item {
                        Text(
                            "Importar um arquivo substitui o texto acima. Nada será consultado ou baixado antes da confirmação.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        OutlinedButton(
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
                    item {
                        HorizontalDivider()
                        VexSectionLabel(
                            "Links válidos: " + reviewed.links.size,
                            if (reviewed.issues.isEmpty()) null else "As linhas rejeitadas não serão adicionadas.",
                            Modifier.padding(top = 12.dp),
                        )
                    }
                    items(reviewed.links, key = { it.line }) { link ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "Linha " + link.line + " • " + link.host,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
                            )
                            HorizontalDivider()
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
                        val candidate = reviewDownloadBatch(text)
                        if (candidate.overLimit) error = "Divida o lote em até 50 linhas preenchidas."
                        else review = candidate
                    }
                }
            },
            enabled = !reading && !submitting && when {
                finished != null -> true
                reviewed != null -> reviewed.links.isNotEmpty() && destinationReady
                else -> text.isNotBlank()
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Text(
                when {
                    finished != null -> "Voltar"
                    submitting -> "Adicionando…"
                    reviewed != null -> "Confirmar e adicionar"
                    else -> "Revisar lote"
                },
            )
        }
    }
}
