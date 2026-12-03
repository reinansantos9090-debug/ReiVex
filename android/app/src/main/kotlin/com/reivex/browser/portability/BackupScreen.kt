package com.reivex.browser.portability

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class BackupDestination { PROJECTS, FAVORITES, DASHBOARD }

@Composable
fun BackupScreen(source: PortableBackupSource, onBack: () -> Unit) {
    var screen by rememberSaveable { mutableStateOf(BackupDestination.PROJECTS) }
    fun back() { screen = BackupDestination.PROJECTS }
    BackHandler(enabled = screen != BackupDestination.PROJECTS) { back() }
    when (screen) {
        BackupDestination.FAVORITES -> BrowserFavoritesBackupScreen(onBack = ::back)
        BackupDestination.DASHBOARD -> DashboardSettingsBackupScreen(onBack = ::back)
        BackupDestination.PROJECTS -> ProjectsBackupScreen(source, onBack,
            onFavorites = { screen = BackupDestination.FAVORITES },
            onDashboard = { screen = BackupDestination.DASHBOARD })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectsBackupScreen(
    source: PortableBackupSource,
    onBack: () -> Unit,
    onFavorites: () -> Unit,
    onDashboard: () -> Unit,
) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val scope = rememberCoroutineScope()
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var section by rememberSaveable { mutableStateOf(PortableExportSection.PROJECTS) }
    var preview by remember { mutableStateOf<PortableRestorePreview?>(null) }
    var confirmReplace by remember { mutableStateOf(false) }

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
                    PortableBackupException.Reason.VERSION -> "Este arquivo usa uma versão de backup incompatível."
                    PortableBackupException.Reason.CHECKSUM -> "A verificação de integridade falhou. Nada foi importado."
                    PortableBackupException.Reason.SIZE -> "O arquivo ou os registros excedem o limite de backup."
                    PortableBackupException.Reason.FORMAT -> "O arquivo não segue o formato de backup do ReiVex."
                    PortableBackupException.Reason.STALE -> {
                        preview = null
                        "Os dados locais mudaram após a prévia. Abra o arquivo novamente."
                    }
                    null -> "Não foi possível concluir a operação. Verifique o arquivo ou escolha outro local."
                }
            } finally {
                busy = false
            }
        }
    }

    fun save(uri: Uri, format: PortableExportFormat?) {
        // Snapshot and validate before opening the output stream.
        val selectedSection = section
        runWork {
            withContext(Dispatchers.IO) {
                val data = source.snapshot()
                val bytes = if (format == null) PortableBackupCodec.encode(data)
                    else PortableExport.encode(data, selectedSection, format)
                resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                    ?: error("No output stream")
            }
            message = if (format == null) "Backup salvo." else "Exportação salva."
        }
    }

    val backup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        if (it != null) save(it, null)
    }
    val exportJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PortableExportFormat.JSON.mimeType)) {
        if (it != null) save(it, PortableExportFormat.JSON)
    }
    val exportCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PortableExportFormat.CSV.mimeType)) {
        if (it != null) save(it, PortableExportFormat.CSV)
    }
    val exportText = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PortableExportFormat.TEXT.mimeType)) {
        if (it != null) save(it, PortableExportFormat.TEXT)
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runWork {
            preview = withContext(Dispatchers.IO) {
                val decoded = resolver.openInputStream(uri)?.use(PortableBackupCodec::decode)
                    ?: error("No input stream")
                source.checkSupported(decoded)
                PortableRestorePreview.create(decoded, source.snapshot())
            }
        }
    }

    fun restore(parsed: PortableRestorePreview, mode: PortableRestoreMode) {
        confirmReplace = false
        runWork {
            source.restore(parsed, mode)
            preview = null
            message = if (mode == PortableRestoreMode.MERGE_KEEP_LOCAL) "Backup mesclado." else "Backup restaurado."
        }
    }

    BackHandler(enabled = busy) { }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Backup e exportação") },
            navigationIcon = { TextButton(onClick = onBack, enabled = !busy) { Text("Voltar") } },
        )
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Escolha onde salvar. Os arquivos não são criptografados e podem conter seus projetos e suas notas.")
            Text(source.scopeDescription)
            TextButton(onClick = onFavorites, enabled = !busy) { Text("Backup de favoritos do navegador") }
            TextButton(onClick = onDashboard, enabled = !busy) { Text("Backup do layout do painel") }
            Text("Links de navegação são reduzidos ao endereço do site; parâmetros e permissões não são copiados.")
            Text("Não inclui cookies, credenciais do app, downloads, navegação privada nem permissões de arquivos.")
            Button(onClick = { backup.launch("reivex-backup.json") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("Criar backup JSON")
            }
            Button(onClick = { importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Abrir backup e ver prévia") }
            Text("Exportar somente")
            PortableExportSection.entries.forEach { option ->
                FilterChip(section == option, onClick = { section = option }, label = { Text(option.title) }, enabled = !busy)
            }
            TextButton(onClick = { exportJson.launch("reivex-exportacao.json") }, enabled = !busy) { Text("Salvar JSON") }
            TextButton(onClick = { exportCsv.launch("reivex-exportacao.csv") }, enabled = !busy) { Text("Salvar CSV") }
            TextButton(onClick = { exportText.launch("reivex-exportacao.txt") }, enabled = !busy) { Text("Salvar texto") }
            if (busy) Text("Processando…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }

    preview?.takeIf { !busy }?.let { parsed ->
        val payload = parsed.incoming
        fun close() { confirmReplace = false; preview = null }
        if (confirmReplace) {
            AlertDialog(
                onDismissRequest = { confirmReplace = false },
                title = { Text("Substituir os dados locais?") },
                text = { Text("Isso remove os registros locais incluídos no escopo do backup e grava os do arquivo. Downloads e dados privados não serão alterados.") },
                confirmButton = {
                    TextButton(onClick = { restore(parsed, PortableRestoreMode.REPLACE_PORTABLE) }) { Text("Substituir") }
                },
                dismissButton = { TextButton(onClick = { confirmReplace = false }) { Text("Voltar") } },
            )
        } else {
            AlertDialog(
                onDismissRequest = ::close,
                title = { Text("Prévia do backup") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text("${payload.projects.size} projetos, ${payload.entries.size} itens de projeto")
                        if (payload.favorites.isNotEmpty() || payload.history.isNotEmpty()) {
                            Text("${payload.favorites.size} favoritos, ${payload.history.size} registros de histórico")
                        }
                        if (payload.preferences.browserProtection != null) Text("Inclui preferência de proteção")
                        Text("${parsed.localRecordCount} registros locais. ${parsed.conflicts} conflitos com dados existentes.")
                        Text("Mesclar mantém os dados locais e não importa novos itens de projetos em conflito.")
                        TextButton(onClick = { confirmReplace = true }) { Text("Substituir dados locais…") }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { restore(parsed, PortableRestoreMode.MERGE_KEEP_LOCAL) }) { Text("Mesclar") }
                },
                dismissButton = { TextButton(onClick = ::close) { Text("Cancelar") } },
            )
        }
    }
}
