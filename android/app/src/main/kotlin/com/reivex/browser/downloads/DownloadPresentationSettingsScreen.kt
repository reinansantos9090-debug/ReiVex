package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.reivex.browser.settings.SettingsSwitch
import com.reivex.browser.settings.SettingsHeader
import com.reivex.browser.settings.SettingsSectionLabel

/** Focused display options only; they do not change the transfer engine. */
@Composable
internal fun DownloadPresentationSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { DownloadPresentationPreferences(context) }
    var revision by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }
    var showHeight by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
      SettingsHeader("Exibição de downloads", onBack = onBack)
      LazyColumn(
        Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        item { SettingsSectionLabel("Filtros") }
        item {
            presentationSwitch(
                "Filtro por tipo de arquivo",
                "Mostra Categorias no menu de três pontos de Downloads.",
                remember(revision) { prefs.showCategoryFilter },
            ) { prefs.showCategoryFilter = it; revision++ }
        }
        item {
            presentationSwitch(
                "Filtro por período",
                "Permite limitar a lista aos downloads das últimas 24 horas, 7 ou 30 dias.",
                remember(revision) { prefs.showAgeFilter },
            ) { prefs.showAgeFilter = it; revision++ }
        }
        item { SettingsSectionLabel("Progresso") }
        item {
            ListItem(
                headlineContent = { Text("Informação de progresso") },
                supportingContent = { Text(remember(revision) { prefs.progressDisplay.label }) },
                trailingContent = { Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface) },
                modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { menu = true },
                colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
            )
        }
        item {
            presentationSwitch(
                "Mostrar tempo estimado",
                "Exibe uma estimativa apenas quando há tamanho e velocidade válidos.",
                remember(revision) { prefs.showEstimatedTime },
            ) { prefs.showEstimatedTime = it; revision++ }
        }
        item {
            presentationSwitch(
                "Mostrar progresso das partes",
                "Exibe o avanço de partes HLS quando o mecanismo informa esse total. Não cria dados de partes fictícios.",
                remember(revision) { prefs.showPlaylistPartProgress },
            ) { prefs.showPlaylistPartProgress = it; revision++ }
        }
        item {
            presentationSwitch(
                "Velocidade em bits por segundo",
                "Converte a velocidade real informada pelo download de bytes para bits.",
                remember(revision) { prefs.speedInBits },
            ) { prefs.speedInBits = it; revision++ }
        }
        item {
            presentationSwitch(
                "Barra de progresso na parte inferior",
                "Altera somente a posição da barra em cada item.",
                remember(revision) { prefs.showProgressAtBottom },
            ) { prefs.showProgressAtBottom = it; revision++ }
        }
        item {
            ListItem(
                headlineContent = { Text("Altura da barra") },
                supportingContent = { Text("${remember(revision) { prefs.progressHeightDp }} dp") },
                trailingContent = { Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface) },
                modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { showHeight = true },
                colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
            )
        }
        item { SettingsSectionLabel("Nomes de arquivos") }
        item {
            presentationSwitch(
                "Mostrar o nome completo",
                "Permite que nomes longos ocupem mais linhas no cartão.",
                remember(revision) { prefs.showFullFilename },
            ) { prefs.showFullFilename = it; revision++ }
        }
        item {
            presentationSwitch(
                "Abrir a fila pelo ícone do arquivo",
                "Quando houver progresso, tocar no ícone do cartão abre a fila de downloads.",
                remember(revision) { prefs.showQueueFromFileIcon },
            ) { prefs.showQueueFromFileIcon = it; revision++ }
        }
        item { SettingsSectionLabel("Atalhos e atualização") }
        item {
            presentationSwitch(
                "Atualizar ao puxar a lista",
                "Atualiza os dados locais da fila; não inicia nem repete downloads.",
                remember(revision) { prefs.pullToRefresh },
            ) { prefs.pullToRefresh = it; revision++ }
        }
        item {
            presentationSwitch(
                "Botão flutuante do navegador",
                "Adiciona um atalho para abrir o navegador junto do botão Adicionar.",
                remember(revision) { prefs.showFloatingBrowser },
            ) { prefs.showFloatingBrowser = it; revision++ }
        }
        item {
            presentationSwitch(
                "Trocar a ordem dos botões flutuantes",
                "Move o navegador para baixo e Adicionar para cima. Disponível quando o atalho do navegador está ativo.",
                remember(revision) { prefs.swapFloatingButtons },
                enabled = remember(revision) { prefs.showFloatingBrowser },
            ) { prefs.swapFloatingButtons = it; revision++ }
        }
      }
    }

    if (menu) {
        VexAlertDialog(
            onDismissRequest = { menu = false },
            title = { Text("Informação de progresso") },
            text = {
                Column {
                    DownloadProgressDisplay.entries.forEach { format ->
                        DropdownMenuItem(
                            text = { Text(format.label) },
                            onClick = { prefs.progressDisplay = format; revision++; menu = false },
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { menu = false }) { Text("Fechar") } },
        )
    }
    if (showHeight) {
        var selected by remember(revision) { mutableIntStateOf(prefs.progressHeightDp) }
        VexAlertDialog(
            onDismissRequest = { showHeight = false },
            title = { Text("Altura da barra") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text("$selected dp")
                    Slider(
                        value = selected.toFloat(),
                        onValueChange = { selected = it.toInt().coerceIn(2, 12) },
                        valueRange = 2f..12f,
                        steps = 9,
                    )
                }
            },
            confirmButton = { TextButton(onClick = {
                prefs.progressHeightDp = selected
                revision++
                showHeight = false
            }) { Text("Salvar") } },
            dismissButton = { TextButton(onClick = { showHeight = false }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun presentationSwitch(title: String, detail: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(detail) },
        trailingContent = { SettingsSwitch(checked = checked, onCheckedChange = onChange, enabled = enabled) },
        modifier = Modifier.clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) },
        colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
    )
}
