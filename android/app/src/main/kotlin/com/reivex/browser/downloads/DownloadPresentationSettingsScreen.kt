package com.reivex.browser.downloads

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.selection.selectableGroup
import com.reivex.browser.settings.SettingsToggleRow
import com.reivex.browser.settings.SettingsRadioRow
import com.reivex.browser.settings.SettingsActionRow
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
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.Height
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Segment
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VerticalAlignBottom
import androidx.compose.material.icons.rounded.WrapText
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
    var showDensity by remember { mutableStateOf(false) }
    var showSpeedDisplay by remember { mutableStateOf(false) }
    var colorTarget by remember { mutableStateOf<DownloadRowColorTarget?>(null) }

    Column(Modifier.fillMaxSize(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
      SettingsHeader("Exibição de downloads", onBack = onBack)
      LazyColumn(
        Modifier.weight(1f).widthIn(max = 760.dp).fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        item { SettingsSectionLabel("Lista e menus") }
        item {
            SettingsActionRow("Altura dos cartões", remember(revision) { prefs.rowDensity.label }, icon = Icons.Rounded.Height) { showDensity = true }
        }
        item {
            presentationSwitch(
                Icons.Rounded.ViewAgenda, "Combinar fila e concluídos",
                "Adiciona o filtro Fila e concluídos, com seções na mesma lista. Não muda a fila.",
                remember(revision) { prefs.combineQueueAndCompleted },
            ) { prefs.combineQueueAndCompleted = it; revision++ }
        }
        item {
            presentationSwitch(
                Icons.Rounded.FormatListNumbered, "Agrupar opções do menu",
                "Separa ferramentas, filtros e comandos por assunto, sem ocultar funções.",
                remember(revision) { prefs.groupMenu },
            ) { prefs.groupMenu = it; revision++ }
        }
        item { SettingsSectionLabel("Cores dos cartões") }
        DownloadRowColorTarget.entries.forEach { target ->
            item(key = target.key) {
                SettingsActionRow(target.label, remember(revision) { prefs.rowTone(target).label }, icon = Icons.Rounded.Palette) {
                    colorTarget = target
                }
            }
        }
        item { SettingsSectionLabel("Filtros") }
        item {
            presentationSwitch(
                Icons.Rounded.FilterAlt, "Filtro por tipo de arquivo",
                "Mostra Categorias no menu de três pontos de Downloads.",
                remember(revision) { prefs.showCategoryFilter },
            ) { prefs.showCategoryFilter = it; revision++ }
        }
        item {
            presentationSwitch(
                Icons.Rounded.DateRange, "Filtro por período",
                "Mostra datas de calendário, período personalizado e as últimas 24 horas, 7 ou 30 dias.",
                remember(revision) { prefs.showAgeFilter },
            ) { prefs.showAgeFilter = it; revision++ }
        }
        item { SettingsSectionLabel("Progresso") }
        item {
            SettingsActionRow("Informação de progresso", remember(revision) { prefs.progressDisplay.label }, icon = Icons.Rounded.DataUsage) { menu = true }
        }
        item {
            presentationSwitch(
                Icons.Rounded.Timer, "Mostrar tempo estimado",
                "Exibe uma estimativa apenas quando há tamanho e velocidade válidos.",
                remember(revision) { prefs.showEstimatedTime },
            ) { prefs.showEstimatedTime = it; revision++ }
        }
        item {
            presentationSwitch(
                Icons.Rounded.Segment, "Mostrar progresso das partes",
                "Exibe o avanço de partes HLS quando o mecanismo informa esse total. Não cria dados de partes fictícios.",
                remember(revision) { prefs.showPlaylistPartProgress },
            ) { prefs.showPlaylistPartProgress = it; revision++ }
        }
        item {
            presentationSwitch(
                Icons.Rounded.Speed, "Velocidade em bits por segundo",
                "Converte a velocidade real informada pelo download de bytes para bits.",
                remember(revision) { prefs.speedInBits },
            ) { prefs.speedInBits = it; revision++ }
        }
        item {
            presentationSwitch(
                Icons.Rounded.VerticalAlignBottom, "Barra de progresso na parte inferior",
                "Altera somente a posição da barra em cada item.",
                remember(revision) { prefs.showProgressAtBottom },
            ) { prefs.showProgressAtBottom = it; revision++ }
        }
        item {
            SettingsActionRow("Altura da barra", "${remember(revision) { prefs.progressHeightDp }} dp", icon = Icons.Rounded.Height) { showHeight = true }
        }
        item {
            presentationSwitch(
                Icons.Rounded.DataUsage, "Mostrar tamanho",
                "Permite mostrar o tamanho recebido e o total conforme a opção Informação de progresso.",
                remember(revision) { prefs.showSize },
            ) { prefs.showSize = it; revision++ }
        }
        item {
            presentationSwitch(
                Icons.Rounded.Speed, "Mostrar velocidade em cada cartão",
                "Não muda as estatísticas da fila nem a velocidade de transferência.",
                remember(revision) { prefs.showSpeed },
            ) { prefs.showSpeed = it; revision++ }
        }
        item {
            SettingsActionRow("Velocidade mostrada", remember(revision) { prefs.speedDisplay.label }, icon = Icons.Rounded.Speed) {
                showSpeedDisplay = true
            }
        }
        item { SettingsSectionLabel("Nomes de arquivos") }
        item {
            presentationSwitch(
                Icons.Rounded.WrapText, "Mostrar o nome completo",
                "Permite que nomes longos ocupem mais linhas no cartão.",
                remember(revision) { prefs.showFullFilename },
            ) { prefs.showFullFilename = it; revision++ }
        }
        item {
            presentationSwitch(
                Icons.Rounded.FormatListNumbered, "Abrir a fila pelo ícone do arquivo",
                "Quando houver progresso, tocar no ícone do cartão abre a fila de downloads.",
                remember(revision) { prefs.showQueueFromFileIcon },
            ) { prefs.showQueueFromFileIcon = it; revision++ }
        }
        item { SettingsSectionLabel("Atalhos e atualização") }
        item {
            presentationSwitch(
                Icons.Rounded.Refresh, "Atualizar ao puxar a lista",
                "Atualiza os dados locais da fila; não inicia nem repete downloads.",
                remember(revision) { prefs.pullToRefresh },
            ) { prefs.pullToRefresh = it; revision++ }
        }
        item {
            presentationSwitch(
                Icons.Rounded.Public, "Botão flutuante do navegador",
                "Adiciona um atalho para abrir o navegador junto do botão Adicionar.",
                remember(revision) { prefs.showFloatingBrowser },
            ) { prefs.showFloatingBrowser = it; revision++ }
        }
        item {
            presentationSwitch(
                Icons.Rounded.SwapVert, "Trocar a ordem dos botões flutuantes",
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
                Column(Modifier.selectableGroup()) {
                    DownloadProgressDisplay.entries.forEach { format ->
                        SettingsRadioRow(format.label, selected = prefs.progressDisplay == format) {
                            prefs.progressDisplay = format
                            revision++
                            menu = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { menu = false }) { Text("Fechar") } },
        )
    }
    if (showSpeedDisplay) {
        VexAlertDialog(
            onDismissRequest = { showSpeedDisplay = false },
            title = { Text("Velocidade mostrada") },
            text = {
                Column(Modifier.selectableGroup()) {
                    Text("A média conta só os bytes novos da tentativa ativa.",
                        style = MaterialTheme.typography.bodySmall)
                    DownloadSpeedDisplay.entries.forEach { mode ->
                        SettingsRadioRow(mode.label, selected = prefs.speedDisplay == mode) {
                            prefs.speedDisplay = mode
                            revision++
                            showSpeedDisplay = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSpeedDisplay = false }) { Text("Fechar") } },
        )
    }
    if (showDensity) {
        VexAlertDialog(
            onDismissRequest = { showDensity = false },
            title = { Text("Altura dos cartões") },
            text = {
                Column(Modifier.selectableGroup()) {
                    DownloadRowDensity.entries.forEach { density ->
                        SettingsRadioRow(density.label, selected = prefs.rowDensity == density) {
                            prefs.rowDensity = density
                            revision++
                            showDensity = false
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showDensity = false }) { Text("Fechar") } },
        )
    }
    colorTarget?.let { target ->
        VexAlertDialog(
            onDismissRequest = { colorTarget = null },
            title = { Text(target.label) },
            text = {
                Column(Modifier.selectableGroup()) {
                    Text("Usa os tons do tema atual e ajusta o contraste quando necessário.",
                        style = MaterialTheme.typography.bodySmall)
                    DownloadRowTone.entries.forEach { tone ->
                        SettingsRadioRow(tone.label, selected = prefs.rowTone(target) == tone) {
                            prefs.setRowTone(target, tone)
                            revision++
                            colorTarget = null
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { colorTarget = null }) { Text("Fechar") } },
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
private fun presentationSwitch(icon: ImageVector, title: String, detail: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    SettingsToggleRow(title, detail, checked, enabled, icon = icon, onChange = onChange)
}
