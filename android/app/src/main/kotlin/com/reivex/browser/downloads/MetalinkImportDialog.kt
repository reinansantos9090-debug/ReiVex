package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

private const val METALINK_IMPORT_MAX_BYTES = 512 * 1024

@Composable
internal fun MetalinkImportControl(
    enabled: Boolean,
    destination: String,
    destinationLabel: String,
    onPickDestination: () -> Unit,
    onBusy: (Boolean) -> Unit,
    onImported: (DownloadBatchReport) -> Unit,
    onError: (String) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var review by remember { mutableStateOf<MetalinkImportReview?>(null) }
    var busy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            onBusy(true)
            try {
                val (name, bytes) = readMetalinkDocument(app, uri)
                require(name.endsWith(".meta4", true) || name.endsWith(".metalink", true)) {
                    "Escolha um arquivo local com extensão .meta4 ou .metalink."
                }
                when (val parsed = MetalinkImportParser.parse(bytes)) {
                    is MetalinkImportParser.Outcome.Accepted -> {
                        review = MetalinkImportReview.create(parsed.plan)
                    }
                    is MetalinkImportParser.Outcome.Rejected -> {
                        onError("Manifesto Metalink inválido: " + parsed.reason)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onError(failure.message?.takeIf { it.isNotBlank() }
                    ?: "Não foi possível ler o arquivo Metalink.")
            } finally {
                busy = false
                onBusy(false)
            }
        }
    }

    TextButton(
        enabled = enabled && !busy,
        onClick = {
            try {
                picker.launch(arrayOf("*/*"))
            } catch (_: android.content.ActivityNotFoundException) {
                onError("O seletor de arquivos do Android não está disponível.")
            }
        },
    ) { Text("Importar .meta4 / .metalink") }

    val activeReview = review
    if (activeReview != null) {
        val selected = activeReview.selectedIndexes
        AlertDialog(
            onDismissRequest = { if (!busy) review = null },
            title = { Text("Revisar manifesto Metalink") },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Confira o tamanho, o SHA-256 e as fontes. Se uma fonte falhar antes de enviar dados, a próxima confirmada poderá ser tentada. " +
                            "Não são reutilizados cookies ou credenciais do navegador. Confirme apenas um manifesto de confiança.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (activeReview.rows.isEmpty()) {
                        Text("O manifesto não contém arquivos importáveis.")
                    }
                    activeReview.warnings.forEach { warning ->
                        Text(
                            "Aviso: " + warning,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    activeReview.rows.forEach { row ->
                        val file = row.file
                        val checked = row.enabled && row.index in selected
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().toggleable(
                                    value = checked,
                                    enabled = row.enabled && !busy,
                                    role = Role.Checkbox,
                                    onValueChange = { review = activeReview.toggle(row.index) },
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null, enabled = row.enabled && !busy)
                                Text(file.name, style = MaterialTheme.typography.titleSmall)
                            }
                            Text("Tamanho declarado: " + file.size + " bytes",
                                style = MaterialTheme.typography.bodySmall)
                            val hashLabel = file.digest?.let { "${it.algorithm}: ${it.hex}" }
                                ?: "Sem checksum completo"
                            Text(hashLabel, style = MaterialTheme.typography.bodySmall)
                            if (!row.enabled) Text(
                                row.disabledReason.orEmpty(),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            file.sources.distinctBy { it.exactUrl }.forEachIndexed { index, source ->
                                Text(
                                    (if (index == 0) "Fonte primária: " else "Espelho $index: ") + source.exactUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 5,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    activeReview.rows.firstOrNull()?.file?.let { file ->
                        val digest = file.digest
                        if (digest?.algorithm == "SHA-256") {
                            Text("Arquivos selecionados só serão marcados íntegros após validar o SHA-256 completo.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(
                        "Destino: " + destinationLabel.ifBlank { "Downloads/ReiVex" },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = onPickDestination, enabled = !busy) {
                        Text("Escolher outra pasta")
                    }
                    if (activeReview.rows.any { it.file.digest?.algorithm == "SHA-512" }) {
                        Text(
                            "SHA-512 não é compatível com o verificador atual da fila; esses arquivos estão desativados.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy && activeReview.selectedFiles().isNotEmpty(),
                    onClick = {
                        val selectedRows = activeReview.selectedQueueCandidates()
                        if (selectedRows.isEmpty()) return@Button
                        busy = true
                        onBusy(true)
                        val folder = destination
                        val namesByIndex = selectedRows.associate { it.index + 1 to it.name }
                        scope.launch {
                            try {
                                val report = withContext(NonCancellable + Dispatchers.IO) {
                                    require(folder.isBlank() || selectedDownloadTree(app, folder) != null) {
                                        "A pasta escolhida não está mais disponível."
                                    }
                                    val store = DownloadStore(app)
                                    val links = selectedRows.map { row ->
                                        val host = DownloadHttp.validateUrl(row.url).host
                                        DownloadBatchLink(row.index + 1, row.url, host)
                                    }
                                    val filesByIndex = selectedRows.associateBy { it.index + 1 }
                                    submitDownloadBatch(
                                        links = links,
                                        enqueue = { link ->
                                            val candidate = filesByIndex.getValue(link.line)
                                            store.enqueue(
                                                url = link.url,
                                                name = candidate.name,
                                                destination = folder,
                                                expectedHash = candidate.expectedHash,
                                                hashType = candidate.hashType,
                                                headers = emptyMap(),
                                                automaticName = false,
                                                detectedSize = candidate.declaredSize,
                                                detectedExact = false,
                                                preserveExisting = true,
                                                metalinkSources = candidate.sourceUrls,
                                            )
                                        },
                                        schedule = {
                                            DownloadScheduling.schedule(app, userInitiated = true, ensureSuccessor = true)
                                        },
                                    )
                                }
                                review = null
                                val failedNames = report.failedLines.mapNotNull(namesByIndex::get)
                                if (failedNames.isNotEmpty()) {
                                    onError("Não foi possível adicionar estes arquivos: " + failedNames.joinToString())
                                }
                                onImported(report.copy(failedLines = emptyList()))
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                onError(failure.message?.takeIf { it.isNotBlank() }
                                    ?: "Não foi possível adicionar os arquivos Metalink.")
                            } finally {
                                busy = false
                                onBusy(false)
                            }
                        }
                    },
                ) { Text(if (busy) "Processando…" else "Confirmar e adicionar") }
            },
            dismissButton = {
                TextButton(onClick = { if (!busy) review = null }, enabled = !busy) { Text("Cancelar") }
            },
        )
    }
}

private suspend fun readMetalinkDocument(context: Context, uri: Uri): Pair<String, ByteArray> =
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }.orEmpty()
        require(displayName.endsWith(".meta4", true) || displayName.endsWith(".metalink", true)) {
            "Escolha um arquivo local com extensão .meta4 ou .metalink."
        }
        val input = resolver.openInputStream(uri) ?: throw IllegalArgumentException("Não foi possível abrir o arquivo.")
        try {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) {
                    val byte = input.read()
                    if (byte < 0) break
                    require(output.size() < METALINK_IMPORT_MAX_BYTES) { "O arquivo excede 512 KiB." }
                    output.write(byte)
                } else {
                    require(count <= METALINK_IMPORT_MAX_BYTES - output.size()) { "O arquivo excede 512 KiB." }
                    output.write(buffer, 0, count)
                }
            }
            Pair(displayName, output.toByteArray())
        } finally {
            input.close()
        }
    }
