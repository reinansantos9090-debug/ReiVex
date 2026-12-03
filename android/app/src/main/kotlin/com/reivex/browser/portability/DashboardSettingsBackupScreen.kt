package com.reivex.browser.portability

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
import com.reivex.browser.dashboard.DashboardShortcut
import com.reivex.browser.dashboard.DashboardCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardSettingsBackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    val prefs = remember(context) { DashboardLayoutPreferences(context) }
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<DashboardLayoutPreview?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun runWork(work: suspend () -> String?) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                status = work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = when ((e as? PortableBackupException)?.reason) {
                    PortableBackupException.Reason.STALE -> "A organização do painel mudou. Abra o arquivo de novo para revisar."
                    PortableBackupException.Reason.CHECKSUM -> "A verificação de integridade falhou. O painel não foi alterado."
                    PortableBackupException.Reason.FORMAT -> "Este não é um arquivo de organização do painel do ReiVex."
                    PortableBackupException.Reason.VERSION -> "Versão do arquivo de organização incompatível."
                    PortableBackupException.Reason.SIZE -> "O arquivo excede o limite do backup de organização."
                    null -> "Não foi possível concluir. Confira o arquivo e tente novamente."
                }
            } finally {
                busy = false
            }
        }
    }

    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runWork {
            withContext(Dispatchers.IO) {
                val bytes = DashboardSettingsBackup.encode(prefs.snapshot())
                resolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: error("No output stream")
            }
            "Organização do painel salva."
        }
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runWork {
            preview = withContext(Dispatchers.IO) {
                val decoded = resolver.openInputStream(uri)?.use(DashboardSettingsBackup::decodeSettings)
                    ?: error("No input stream")
                prefs.preview(decoded)
            }
            null
        }
    }

    BackHandler(enabled = busy || preview != null) { if (!busy) preview = null }
    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Backup da organização do painel") },
            navigationIcon = { TextButton(onClick = onBack, enabled = !busy) { Text("Voltar") } },
        )
    }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Guarde a ordem dos cartões, quais estão ocultos e os atalhos visíveis em um arquivo JSON.")
            Text("Não inclui outras configurações, dados dos cartões, contas, permissões nem histórico.")
            Button(
                onClick = { saveBackup.launch("reivex-organizacao-painel.json") },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) { Text("Salvar organização") }
            Button(
                onClick = { openBackup.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) { Text("Abrir arquivo e ver prévia") }
            if (busy) Text("Processando…", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            status?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
        }
    }

    preview?.let { proposal ->
        val changed = proposal.changed
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text("Prévia da organização") },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (changed) "Isso aplicará a organização abaixo. Revise antes de restaurar."
                        else "O arquivo já corresponde à organização atual.",
                    )
                    proposal.result.order.forEachIndexed { index, card ->
                        val visibility = if (proposal.result.isVisible(card)) "visível" else "oculto"
                        Text("${index + 1}. ${card.backupLabel()}: $visibility")
                    }
                    val shortcuts = proposal.resultShortcuts
                    Text(when {
                        shortcuts == null -> "Atalhos atuais serão mantidos (arquivo antigo)."
                        shortcuts.isEmpty() -> "Nenhum atalho visível."
                        else -> "Atalhos visíveis: " + shortcuts.joinToString { it.backupLabel() }
                    })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    preview = null
                    if (changed) runWork {
                        val restored = withContext(Dispatchers.IO) { prefs.restore(proposal) }
                        if (restored) "Organização do painel restaurada." else "Nenhuma mudança foi necessária."
                    }
                }) { Text(if (changed) "Restaurar organização" else "Fechar") }
            },
            dismissButton = if (changed) {
                { TextButton(onClick = { preview = null }) { Text("Cancelar") } }
            } else null,
        )
    }
}

private fun DashboardCard.backupLabel(): String = when (this) {
    DashboardCard.DOWNLOADS -> "Downloads"
    DashboardCard.PROJECTS -> "Projetos"
    DashboardCard.ACTIVITY -> "Atividade"
    DashboardCard.UPDATES -> "Acompanhamento"
    DashboardCard.GITHUB_COUNTS -> "GitHub"
}

private fun DashboardShortcut.backupLabel(): String = when (this) {
    DashboardShortcut.DOWNLOADS -> "Downloads"
    DashboardShortcut.BROWSER -> "Navegador"
    DashboardShortcut.PROJECTS -> "Projetos"
    DashboardShortcut.GITHUB -> "GitHub"
    DashboardShortcut.ACTIVITY -> "Atividades"
    DashboardShortcut.UPDATES -> "Atualizações"
    DashboardShortcut.SETTINGS -> "Configurações"
}
