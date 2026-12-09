package com.reivex.browser.portability

import com.reivex.browser.ui.components.VexAlertDialog
import com.reivex.browser.downloads.BROWSER_FAVORITE_LIMIT
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.reivex.browser.profiles.BrowserProfileRepository
import com.reivex.browser.downloads.BrowserStartPageStore
import com.reivex.browser.settings.SettingsSectionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BrowserFavoritesBackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    // Resolve the saved active browser profile once for this screen. Default keeps legacy
    // preferences; a named profile uses its existing workspace-specific preferences.
    val profileRepository = remember(context) { BrowserProfileRepository(context) }
    val selectedProfile = remember(profileRepository) { profileRepository.selectedProfileOrNull() }
    val backup = remember(context, selectedProfile?.workspaceKey) {
        selectedProfile?.let { BrowserFavoritesBackupRepository(BrowserStartPageStore(context, it.workspaceKey)) }
    }
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<BrowserFavoritesImportPreview?>(null) }
    var pendingHtml by remember { mutableStateOf<BrowserFavoritesHtmlImportPreview?>(null) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmHtmlExport by remember { mutableStateOf(false) }

    fun currentBackup(): BrowserFavoritesBackupRepository {
        requirePortable(selectedProfile != null &&
            profileRepository.selectedProfileOrNull()?.id == selectedProfile.id, PortableBackupException.Reason.STALE)
        return requireNotNull(backup)
    }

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
                    PortableBackupException.Reason.STALE -> "Os favoritos ou as pastas mudaram. Abra o arquivo novamente para revisar."
                    PortableBackupException.Reason.CHECKSUM -> "A verificação de integridade falhou. Nenhum favorito foi importado."
                    PortableBackupException.Reason.FORMAT -> "Este arquivo não tem um formato de favoritos compatível."
                    PortableBackupException.Reason.VERSION -> "Versão de arquivo de favoritos incompatível."
                    PortableBackupException.Reason.SIZE -> "O arquivo excede os limites de favoritos, pastas ou tamanho."
                    null -> "Não foi possível concluir. Confira o arquivo e tente novamente."
                }
            } finally { busy = false }
        }
    }

    val exportJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runWork {
            val repository = currentBackup()
            withContext(Dispatchers.IO) {
                val bytes = repository.export()
                resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: error("No output stream")
            }
            message = "Backup JSON salvo no perfil ${selectedProfile?.label}."
        }
    }
    val exportHtml = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        if (uri != null) runWork {
            val repository = currentBackup()
            withContext(Dispatchers.IO) {
                val bytes = repository.exportHtml()
                resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: error("No output stream")
            }
            message = "Favoritos HTML salvos no perfil ${selectedProfile?.label}."
        }
    }
    val importJson = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runWork {
            pendingHtml = null
            val repository = currentBackup()
            pending = withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)?.use(repository::preview) ?: error("No input stream")
            }
        }
    }
    val importHtml = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runWork {
            pending = null
            val repository = currentBackup()
            pendingHtml = withContext(Dispatchers.IO) {
                resolver.openInputStream(uri)?.use(repository::previewHtml) ?: error("No input stream")
            }
        }
    }

    BackHandler(enabled = busy || pending != null || pendingHtml != null) {
        if (!busy) { pending = null; pendingHtml = null }
    }
    PortableBackupPage(title = "Favoritos do navegador", onBack = onBack, busy = busy) {
        SettingsSectionLabel("Perfil do navegador")
        if (selectedProfile == null) {
            Text("Não foi possível identificar o perfil selecionado. Feche e reabra esta tela pelo navegador.")
        } else {
            Text("Perfil selecionado: ${selectedProfile.label}. Os arquivos abaixo afetam somente os favoritos deste perfil.")
            SettingsSectionLabel("Backup JSON legado")
            Text("O formato JSON atual continua disponível. Ele inclui somente origens de sites, sem caminhos, parâmetros, títulos, histórico, sessões privadas, cookies ou configurações.")
            Button(
                onClick = { exportJson.launch("reivex-favoritos.json") },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) { Text("Salvar backup JSON…") }
            OutlinedButton(
                onClick = { pendingHtml = null; importJson.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) { Text("Abrir backup JSON e ver prévia…") }

            SettingsSectionLabel("Favoritos HTML")
            Text("O HTML preserva títulos, pastas e caminhos dos favoritos. Parâmetros, fragmentos e credenciais embutidas não são exportados. Títulos e caminhos ainda podem revelar informações pessoais: guarde o arquivo em local privado.")
            Text("Pastas externas aninhadas são achatadas em uma pasta com o nome ‘Pai / Filho’, pois o ReiVex só armazena pastas planas.")
            Text("A exportação só grava depois que você escolhe o destino no seletor de arquivos. A importação só adiciona após a prévia e sua confirmação.")
            Button(
                onClick = { confirmHtmlExport = true },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) { Text("Salvar favoritos HTML…") }
            OutlinedButton(
                onClick = { pending = null; importHtml.launch(arrayOf("text/html", "application/xhtml+xml", "text/plain", "application/octet-stream")) },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) { Text("Importar HTML e ver prévia…") }
        }
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Processando…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    }

    pending?.let { preview ->
        VexAlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Prévia de importação JSON") },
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
                        val added = withContext(Dispatchers.IO) {
                            currentBackup().apply(preview)
                        }
                        message = if (added == 1) "1 site adicionado." else "$added sites adicionados."
                    }
                }) { Text(if (preview.additions.isEmpty()) "Fechar" else "Adicionar favoritos") }
            },
            dismissButton = if (preview.additions.isEmpty()) null else {
                { TextButton(onClick = { pending = null }) { Text("Cancelar") } }
            },
        )
    }

    if (confirmHtmlExport) VexAlertDialog(
        onDismissRequest = { confirmHtmlExport = false },
        title = { Text("Exportar favoritos em HTML?") },
        text = { Text("O arquivo não é criptografado e pode conter títulos ou caminhos pessoais. Confira onde vai salvá-lo e compartilhe só com quem deve receber esses links.") },
        confirmButton = { TextButton(onClick = {
            confirmHtmlExport = false
            exportHtml.launch("reivex-favoritos.html")
        }) { Text("Escolher destino") } },
        dismissButton = { TextButton(onClick = { confirmHtmlExport = false }) { Text("Cancelar") } },
    )
    pendingHtml?.let { preview ->
        VexAlertDialog(
            onDismissRequest = { pendingHtml = null },
            title = { Text("Prévia de importação HTML") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (preview.additions.isEmpty()) Text("Nenhum favorito novo para importar.")
                    else Text("Serão adicionados ${preview.additions.size} favoritos ao perfil ${selectedProfile?.label}:")
                    preview.additions.forEach { item ->
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(item.title)
                            Text(item.url, style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                            item.folderName?.let {
                                Text("Pasta: $it", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (preview.duplicates > 0) Text("${preview.duplicates} já estavam neste perfil ou repetiam o arquivo.")
                    if (preview.noSpace > 0) Text("${preview.noSpace} não cabem nos limites de favoritos e pastas.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingHtml = null
                    if (preview.additions.isNotEmpty()) runWork {
                        val added = withContext(Dispatchers.IO) {
                            currentBackup().applyHtml(preview)
                        }
                        message = if (added == 1) "1 favorito HTML adicionado." else "$added favoritos HTML adicionados."
                    }
                }) { Text(if (preview.additions.isEmpty()) "Fechar" else "Adicionar favoritos") }
            },
            dismissButton = if (preview.additions.isEmpty()) null else {
                { TextButton(onClick = { pendingHtml = null }) { Text("Cancelar") } }
            },
        )
    }
}
