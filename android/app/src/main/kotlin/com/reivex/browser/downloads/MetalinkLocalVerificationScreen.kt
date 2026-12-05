package com.reivex.browser.downloads

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

@Composable
internal fun MetalinkLocalVerificationScreen(onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var manifest by remember { mutableStateOf<MetalinkImportParser.Plan?>(null) }
    var chosen by remember { mutableStateOf<Int?>(null) }
    // Keep only the OS's temporary read grant, never store or export the URI.
    var localFile by remember { mutableStateOf<Uri?>(null) }
    var localName by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var work by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<MetalinkLocalVerification.Result?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    fun start(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        work = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                block()
            } catch (cancelled: CancellationException) {
                message = "Verificação cancelada."
                throw cancelled
            } catch (_: SecurityException) {
                message = "Não foi possível manter acesso ao arquivo. Escolha-o novamente."
            } catch (_: Exception) {
                message = "Não foi possível ler o arquivo selecionado."
            } finally {
                busy = false
            }
        }
    }

    val pickManifest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reply ->
        val uri = reply.data?.data
        if (reply.resultCode == Activity.RESULT_OK && uri?.scheme == "content") {
            manifest = null
            chosen = null
            result = null
            localFile = null
            localName = null
            start {
                // The shared reader and parser enforce the manifest byte/tree limits.
                val (name, bytes) = readMetalinkDocument(app, uri)
                val parsed = if (!name.endsWith(".meta4", true) && !name.endsWith(".metalink", true)) null
                    else runInterruptible(Dispatchers.IO) { MetalinkImportParser.parse(bytes) }
                if (parsed !is MetalinkImportParser.Outcome.Accepted) {
                    message = "Escolha um manifesto .meta4 ou .metalink válido."
                } else {
                    val plan = parsed.plan
                    manifest = plan
                    chosen = plan.files.withIndex().filter { it.value.digest != null }.singleOrNull()?.index
                    if (plan.files.none { it.digest != null }) {
                        message = "O manifesto não contém uma referência SHA-256 ou SHA-512 para o arquivo inteiro."
                    }
                }
            }
        }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reply ->
        val uri = reply.data?.data
        if (reply.resultCode == Activity.RESULT_OK && uri?.scheme == "content") {
            localFile = uri
            localName = null
            result = null
            message = null
        }
    }
    LaunchedEffect(localFile) {
        val uri = localFile ?: return@LaunchedEffect
        localName = try {
            runInterruptible(Dispatchers.IO) {
                app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    if (it.moveToFirst()) safeDownloadIntegrityName(it.getString(0)) else null
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    fun pick(launch: (Intent) -> Unit) {
        try {
            launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            })
        } catch (_: ActivityNotFoundException) {
            message = "O seletor de arquivos do Android não está disponível."
        }
    }
    fun back() {
        if (busy) work?.cancel() else onBack()
    }

    val entries = manifest?.files.orEmpty()
    val reference = chosen?.let { entries.getOrNull(it) }
    BackHandler(onBack = ::back)
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Verificar com Metalink", "Compare um arquivo local com uma referência de confiança.", onBack = ::back)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                OutlinedButton({ pick { pickManifest.launch(it) } }, enabled = !busy) {
                    Text(if (manifest == null) "Escolher manifesto" else "Trocar manifesto")
                }
                Text("Somente os arquivos que você selecionar serão lidos. Nenhuma fonte do manifesto será acessada.")
                if (busy) OutlinedButton(::back) { Text("Cancelar leitura") }
            }
            if (entries.isNotEmpty()) {
                item { VexSectionLabel("Referência", "Escolha a entrada para comparar com seu arquivo.") }
                itemsIndexed(entries) { index, file ->
                    OutlinedButton(
                        onClick = {
                            chosen = index
                            result = null
                            message = null
                        },
                        enabled = !busy && file.digest != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column {
                            Text(if (index == chosen) "Selecionado: ${file.name}" else file.name)
                            val hash = file.digest?.algorithm ?: "Sem hash do arquivo inteiro"
                            val size = android.text.format.Formatter.formatFileSize(app, file.size)
                            val summary = "$hash • $size"
                            Text(file.pieceTable?.let { "$summary • ${it.pieceCount} peças" } ?: summary,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            if (reference != null) {
                item {
                    OutlinedButton({ pick { pickFile.launch(it) } }, enabled = !busy) {
                        Text(localName ?: if (localFile != null) "Arquivo selecionado" else "Escolher arquivo local")
                    }
                }
                item {
                    val uri = localFile
                    Button(
                        onClick = {
                            if (uri != null) {
                                result = null
                                start {
                                    val active = currentCoroutineContext()
                                    result = runInterruptible(Dispatchers.IO) {
                                        val stream = app.contentResolver.openInputStream(uri) ?: error("Missing file stream")
                                        stream.use { MetalinkLocalVerification.verify(reference, it) { active.ensureActive() } }
                                    }
                                }
                            }
                        },
                        enabled = uri != null && !busy,
                    ) { Text("Comparar arquivo") }
                }
            }
            message?.let { value -> item { Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
            result?.let { value ->
                item {
                    VexSectionLabel("Resultado", metalinkLocalStatusLabel(value.status))
                    if (value.checkedPieces > 0) Text("${value.checkedPieces} peças verificadas.")
                    value.firstMismatchedPiece?.let {
                        Text("${value.mismatchedPieces} peças diferentes. Primeira: $it.")
                    }
                    Text("O resultado só confirma a correspondência com o manifesto escolhido.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun metalinkLocalStatusLabel(status: MetalinkLocalVerification.Status): String = when (status) {
    MetalinkLocalVerification.Status.MATCH -> "O arquivo corresponde à referência."
    MetalinkLocalVerification.Status.HASH_MISMATCH -> "O hash do arquivo inteiro não corresponde."
    MetalinkLocalVerification.Status.PIECE_MISMATCH -> "O hash do arquivo inteiro confere, mas a tabela de peças diverge."
    MetalinkLocalVerification.Status.SHORT -> "O arquivo está incompleto para esta referência."
    MetalinkLocalVerification.Status.EXTRA -> "O arquivo é maior do que a referência."
    MetalinkLocalVerification.Status.INVALID_REFERENCE -> "A referência não é válida para a verificação."
}
