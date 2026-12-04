package com.reivex.browser.settings

import android.app.Activity
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.Icon
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.util.concurrent.Executor

/** Assigns the four ReiVex Quick Settings tiles to safe in-app destinations. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickSettingsTileSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val labels = remember { QuickSettingsTilePreferences.actionLabels() }
    val slots = listOf(
        "Atalho 1" to ReiVexDownloadsTile::class.java,
        "Atalho 2" to ReiVexBrowserTile::class.java,
        "Atalho 3" to ReiVexTorrentsTile::class.java,
        "Atalho 4" to ReiVexHomeTile::class.java,
    )
    val selected = remember { mutableStateMapOf<Int, String>().apply {
        (0..3).forEach { put(it, QuickSettingsTilePreferences.actionId(context, it)) }
    } }
    var editingSlot by remember { mutableIntStateOf(-1) }
    var message by remember { mutableStateOf<String?>(null) }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Atalhos rápidos") },
                navigationIcon = {
                    androidx.compose.material3.IconButton(onClick = onBack) {
                        androidx.compose.material3.Icon(Icons.Filled.ArrowBack, contentDescription = "Voltar")
                    }
                },
            )
        },
    ) { inset ->
        Column(
            Modifier.fillMaxSize().padding(inset).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                "Escolha o que cada atalho do ReiVex abre. Os atalhos só navegam para a tela selecionada; não iniciam downloads nem leem a área de transferência.",
                Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            slots.forEachIndexed { index, (title, service) ->
                ListItem(
                    headlineContent = { Text(title) },
                    supportingContent = { Text(labels[selected[index]] ?: "Downloads") },
                    trailingContent = { androidx.compose.material3.Icon(Icons.Filled.MoreVert, contentDescription = "Escolher ação") },
                    modifier = Modifier.fillMaxWidth().clickable { editingSlot = index },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                )
                Button(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            val owner = activity
                            if (owner == null) {
                                message = "Abra esta opção pela tela do ReiVex para adicionar o atalho."
                            } else {
                                val statusBar = owner.getSystemService(StatusBarManager::class.java)
                                if (statusBar == null) {
                                    message = "Não foi possível abrir o painel de atalhos do Android."
                                } else statusBar.requestAddTileService(
                                    ComponentName(owner, service),
                                    "ReiVex · ${labels[selected[index]] ?: "Downloads"}",
                                    Icon.createWithResource(owner, com.reivex.browser.R.mipmap.ic_launcher),
                                    Executor { runnable -> owner.runOnUiThread(runnable) },
                                ) { result ->
                                    message = when (result) {
                                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Atalho adicionado. Você já pode usá-lo no painel rápido."
                                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "Esse atalho já está no painel rápido."
                                        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "O Android não adicionou o atalho. Você pode adicioná-lo pelo botão Editar do painel rápido."
                                        else -> "O painel do Android recebeu o pedido de adicionar o atalho."
                                    }
                                }
                            }
                        } else {
                            message = "No Android, abra o painel rápido, toque em Editar e arraste o atalho do ReiVex para a área ativa."
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) { Text("Adicionar ${title.lowercase()} ao painel") }
                HorizontalDivider()
            }
            message?.let { Text(it, Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }

    if (editingSlot in 0..3) {
        val index = editingSlot
        AlertDialog(
            onDismissRequest = { editingSlot = -1 },
            title = { Text("Ação do atalho ${index + 1}") },
            text = {
                Column {
                    labels.forEach { (actionId, label) ->
                        TextButton(
                            onClick = {
                                QuickSettingsTilePreferences.setActionId(context, index, actionId)
                                selected[index] = actionId
                                editingSlot = -1
                                message = "Ação salva. Se o atalho já estiver adicionado, remova-o e adicione novamente para atualizar o rótulo."
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(label) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { editingSlot = -1 }) { Text("Fechar") } },
        )
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper && current !is Activity) current = current.baseContext
    return current as? Activity
}
