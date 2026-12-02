package com.reivex.browser.settings

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.reivex.browser.BuildConfig
import com.reivex.browser.downloads.DownloadSettingsScreen
import com.reivex.browser.downloads.DownloadSnapshots
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun PlatformSettingsScreen(
    onBack: () -> Unit,
    onGitHub: () -> Unit,
    onUpdates: () -> Unit,
    onActivity: () -> Unit,
    onBackup: () -> Unit,
) {
    var downloads by remember { mutableStateOf(false) }
    if (downloads) {
        androidx.activity.compose.BackHandler { downloads = false }
        DownloadSettingsScreen(onBack = { downloads = false })
        return
    }
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val rows by DownloadSnapshots.items.collectAsState()
    val completedBytes = rows.filter { it.state == "COMPLETE" }.sumOf { it.bytes.coerceIn(0, 4_398_046_511_104L) }
    val faviconDir = remember(context) { File(context.filesDir, "browser-favicons") }
    var faviconBytes by remember { mutableLongStateOf(0L) }
    var databaseBytes by remember { mutableLongStateOf(0L) }
    var refresh by remember { mutableIntStateOf(0) }
    var clear by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(context, refresh) {
        val usage = withContext(Dispatchers.IO) {
            val icons = faviconDir.listFiles().orEmpty().filter { it.isFile && it.extension == "png" }.sumOf { it.length() }
            val databases = context.databaseList().sumOf { context.getDatabasePath(it).length() }
            icons to databases
        }
        faviconBytes = usage.first
        databaseBytes = usage.second
    }
    var cleanRequest by remember { mutableIntStateOf(0) }
    LaunchedEffect(cleanRequest) {
        if (cleanRequest == 0) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            faviconDir.listFiles().orEmpty().filter { it.isFile && it.extension == "png" }.forEach { it.delete() }
        }
        refresh++
    }
    if (clear) AlertDialog(
        onDismissRequest = { clear = false },
        title = { Text("Limpar miniaturas dos sites?") },
        text = { Text("Remove apenas ícones locais. Não apaga favoritos, sessões, dados dos sites nem downloads.") },
        confirmButton = { TextButton(onClick = { clear = false; cleanRequest++ }) { Text("Limpar ícones") } },
        dismissButton = { TextButton(onClick = { clear = false }) { Text("Cancelar") } },
    )
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(onClick = onBack) { Text("Voltar") }
        Text("Configurações", style = MaterialTheme.typography.headlineSmall)
        Text("Ferramentas e integrações", style = MaterialTheme.typography.titleMedium)
        SettingsAction("Downloads e navegador", "Pastas, transferências, filtragem e perfis de download.") { downloads = true }
        SettingsAction("GitHub", "Conectar e gerenciar o acesso no módulo GitHub.", onGitHub)
        SettingsAction("Atualizações", "Gerenciar fontes e frequência de verificação.", onUpdates)
        SettingsAction("Atividades", "Consultar e administrar o histórico local.", onActivity)
        SettingsAction("Backup e exportação", "Revisar o conteúdo antes de exportar ou restaurar.", onBackup)
        SettingsAction("Notificações", "Controle as categorias de notificação nas configurações do Android.") {
            val intent = if (Build.VERSION.SDK_INT >= 26) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))
            runCatching { context.startActivity(intent) }.onFailure { failure = "Não foi possível abrir o Android." }
        }
        Text("Armazenamento", style = MaterialTheme.typography.titleMedium)
        Text("Arquivos concluídos registrados: " + Formatter.formatFileSize(context, completedBytes))
        Text("Arquivos dos bancos locais: " + Formatter.formatFileSize(context, databaseBytes))
        Text("Ícones locais do navegador: " + Formatter.formatFileSize(context, faviconBytes))
        TextButton(onClick = { clear = true }) { Text("Limpar somente ícones do navegador") }
        Text("Sobre o ReiVex", style = MaterialTheme.typography.titleMedium)
        Text("Versão ${BuildConfig.VERSION_NAME} · Compilação ${BuildConfig.VERSION_CODE}")
        Text("Código ReiVex sob Apache-2.0. Componentes de terceiros têm suas próprias licenças.")
        TextButton(onClick = { links.openUri("https://github.com/reinansantos9090-debug/ReiVex/blob/main/NOTICE") }) { Text("Licenças e créditos") }
        TextButton(onClick = { links.openUri("https://github.com/reinansantos9090-debug/ReiVex") }) { Text("Repositório oficial") }
        if (failure != null) Text(failure.orEmpty(), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun SettingsAction(title: String, description: String, action: () -> Unit) {
    OutlinedCard(onClick = action, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodySmall)
        }
    }
}
