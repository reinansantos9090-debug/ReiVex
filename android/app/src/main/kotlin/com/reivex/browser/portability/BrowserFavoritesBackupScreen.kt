package com.reivex.browser.portability

import com.reivex.browser.downloads.BROWSER_FAVORITE_LIMIT
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.reivex.browser.downloads.BrowserStartPageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserFavoritesBackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    val backup = remember(context) { BrowserFavoritesBackupRepository(BrowserStartPageStore(context)) }
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<BrowserFavoritesImportPreview?>(null) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun runWork(work: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = when ((e as? PortableBackupException)?.reason) {
                    PortableBackupException.Reason.STALE -> "Os favoritos mudaram. Abra o arquivo novamente para revisar."
                    PortableBackupException.Reason.CHECKSUM -> "A verificação de integridade falhou. Nenhum favorito foi importado."
                    PortableBackupException.Reason.FORMAT -> "Este não é um arquivo de favoritos do navegador do ReiVex."
                    PortableBackupException.Reason.VERSION -> "Versão de arquivo de favoritos incompatível."
                    PortableBackupException.Reason.SIZE -> "O arquivo excede os limites do backup de favoritos."
                    null -> "Não foi possível concluir. Confira o arquivo e tente novamente."
                }
            } finally {
                busy = false
            }
        }
    }

    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runWork {
            withContext(Dispatchers.IO) {
                val bytes = backup.export()
                resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: error("No output stream")
            }
            message = "Arquivo de favoritos salvo."
        }
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runWork {
            pending = withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)?.use(backup::preview) ?: error("No input stream")
            }
        }
    }

    BackHandler(enabled = busy || pending != null) { if (!busy) pending = null }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Backup de favoritos") },
            navigationIcon = { TextButton(onClick = onBack, enabled = !busy) { Text("Voltar") } },
        )
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Salve um arquivo JSON com os sites dos favoritos do navegador normal. O arquivo não é criptografado.")
            Text("Só o endereço principal de cada site é salvo. Caminhos, parâmetros, títulos, histórico, sessões privadas, cookies e configurações ficam de fora.")
            Text("A importação só adiciona sites. Os favoritos existentes ficam intactos.")
            Button(
                onClick = { exportFile.launch("reivex-favoritos.json") },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) { Text("Salvar favoritos em arquivo") }
            Button(
                onClick = { importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) { Text("Abrir arquivo e ver prévia") }
            if (busy) Text("Processando…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }

    pending?.let { preview ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Prévia de importação") },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (preview.additions.isEmpty()) Text("Nenhum site novo para importar.")
                    else Text("Serão adicionados ${preview.additions.size} sites:")
                    preview.additions.forEach { Text(it) }
                    if (preview.duplicates > 0) Text("${preview.duplicates} já estavam nos favoritos.")
                    if (preview.noSpace > 0) Text("${preview.noSpace} não cabem no limite de $BROWSER_FAVORITE_LIMIT.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pending = null
                    if (preview.additions.isNotEmpty()) runWork {
                        val added = withContext(Dispatchers.IO) { backup.apply(preview) }
                        message = if (added == 1) "1 site adicionado." else "$added sites adicionados."
                    }
                }) { Text(if (preview.additions.isEmpty()) "Fechar" else "Adicionar favoritos") }
            },
            dismissButton = if (preview.additions.isEmpty()) null else {
                { TextButton(onClick = { pending = null }) { Text("Cancelar") } }
            },
        )
    }
}
