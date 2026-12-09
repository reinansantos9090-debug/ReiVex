package com.reivex.browser.downloads

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.settings.SettingsFlatRow
import com.reivex.browser.settings.SettingsNavLayout
import com.reivex.browser.ui.components.VexAlertDialog
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val DownloadCustomCategoryIcon.glyph: ImageVector
    get() = when (this) {
        DownloadCustomCategoryIcon.FOLDER -> Icons.Rounded.Folder
        DownloadCustomCategoryIcon.DOCUMENT -> Icons.Rounded.Description
        DownloadCustomCategoryIcon.VIDEO -> Icons.Rounded.VideoLibrary
        DownloadCustomCategoryIcon.MUSIC -> Icons.Rounded.MusicNote
        DownloadCustomCategoryIcon.IMAGE -> Icons.Rounded.Image
        DownloadCustomCategoryIcon.STAR -> Icons.Rounded.Star
    }

@Composable
internal fun DownloadCustomCategorySettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { DownloadCustomCategoryStore(context) }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf<DownloadCustomCategorySnapshot?>(null) }
    var selected by remember { mutableStateOf<DownloadCustomCategory?>(null) }
    var remove by remember { mutableStateOf<DownloadCustomCategory?>(null) }
    var note by remember { mutableStateOf("") }
    var writing by remember { mutableStateOf(false) }
    LaunchedEffect(revision) {
        try { snapshot = store.snapshot() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { snapshot = null; note = "Não foi possível ler as categorias." }
    }
    fun save(entries: List<DownloadCustomCategory>) {
        val previous = snapshot?.entries ?: return
        writing = true
        note = ""
        scope.launch {
            try {
                store.write(previous, entries)
                snapshot = store.snapshot()
                selected = null
                remove = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (rejected: IllegalArgumentException) {
                note = rejected.message ?: "Não foi possível salvar a categoria."
            } catch (_: Exception) {
                note = "Não foi possível salvar a categoria. Atualize e tente novamente."
            } finally { writing = false }
        }
    }
    SettingsNavLayout("Categorias personalizadas", onBack) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp)) {
            Text("Organize os downloads por extensão. As categorias originais, a biblioteca e os arquivos ficam como estão.",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            Text("A pasta é opcional e vale para novos downloads comuns. Uma pasta escolhida manualmente ou uma regra de pasta tem prioridade.",
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
            val categories = snapshot
            if (categories != null) {
                for (category in categories.entries) SettingsFlatRow(
                    category.icon.glyph,
                    category.title,
                    category.extensions.joinToString(", ") + when {
                        category.destination == null -> " · Pasta padrão e regras"
                        category.destination in categories.writableDestinations -> " · Pasta própria autorizada"
                        else -> " · Pasta própria sem autorização"
                    },
                ) { if (!writing) { note = ""; selected = category } }
                if (categories.entries.isEmpty()) Text("Nenhuma categoria personalizada.", Modifier.padding(16.dp))
                TextButton(
                    enabled = !writing && categories.entries.size < DownloadCustomCategoryPolicy.LIMIT,
                    onClick = {
                        note = ""
                        selected = DownloadCustomCategory(UUID.randomUUID().toString(), "",
                            DownloadCustomCategoryIcon.FOLDER, emptyList())
                    },
                ) { Text("Nova categoria") }
            } else TextButton(enabled = !writing, onClick = { note = ""; revision++ }) { Text("Tentar novamente") }
            if (note.isNotBlank()) Text(note, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
        }
    }
    val category = selected
    val categories = snapshot?.entries
    if (category != null && categories != null) {
        val existing = categories.any { it.id == category.id }
        DownloadCustomCategoryDialog(category, writing, existing, note,
            onSave = { updated ->
                save(if (existing) categories.map { if (it.id == updated.id) updated else it } else categories + updated)
            },
            onRemove = { remove = category; selected = null },
            onDismiss = { if (!writing) { selected = null; note = "" } })
    }
    remove?.let { removed ->
        VexAlertDialog(
            onDismissRequest = { if (!writing) remove = null },
            title = { Text("Remover categoria?") },
            text = { Text("Apenas a categoria será removida. A pasta, os arquivos e os registros existentes serão preservados.") },
            confirmButton = {
                TextButton(enabled = !writing && categories != null, onClick = {
                    save(checkNotNull(categories).filterNot { it.id == removed.id })
                }) { Text("Remover") }
            },
            dismissButton = { TextButton(enabled = !writing, onClick = { remove = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun DownloadCustomCategoryDialog(
    category: DownloadCustomCategory, writing: Boolean, existing: Boolean, saveError: String,
    onSave: (DownloadCustomCategory) -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember(category.id) { mutableStateOf(category.title) }
    var extensions by remember(category.id) { mutableStateOf(category.extensions.joinToString(", ")) }
    var icon by remember(category.id) { mutableStateOf(category.icon) }
    var iconMenu by remember { mutableStateOf(false) }
    var destination by remember(category.id) { mutableStateOf(category.destination) }
    var folderName by remember { mutableStateOf<String?>(null) }
    var folderError by remember { mutableStateOf("") }
    var folderBusy by remember { mutableStateOf(false) }
    LaunchedEffect(destination) {
        folderName = withContext(Dispatchers.IO) { destination?.let { downloadTreeName(context, it) } }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            folderBusy = true
            folderError = ""
            scope.launch {
                try {
                    require(DownloadCustomCategoryPolicy.safeTreeText(uri.toString()))
                    withContext(Dispatchers.IO) { persistDownloadTree(context, uri) }
                    destination = uri.toString()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    folderError = "Escolha uma pasta local com permissão persistente de leitura e gravação."
                } finally { folderBusy = false }
            }
        }
    }
    val validatedExtensions = DownloadCustomCategoryPolicy.parseExtensions(extensions)
    VexAlertDialog(
        onDismissRequest = { if (!writing && !folderBusy) onDismiss() },
        title = { Text(if (existing) "Editar categoria" else "Nova categoria") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it.take(DownloadCustomCategoryPolicy.MAX_TITLE) },
                    label = { Text("Nome") }, singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !writing)
                OutlinedTextField(extensions, { extensions = it.take(512) }, label = { Text("Extensões") },
                    supportingText = { Text("Ex.: pdf, epub, 7z") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), enabled = !writing)
                Column {
                    TextButton(enabled = !writing, onClick = { iconMenu = true }) {
                        Icon(icon.glyph, contentDescription = null)
                        Text("Ícone: ${icon.label}", Modifier.padding(start = 8.dp))
                    }
                    DropdownMenu(iconMenu, onDismissRequest = { iconMenu = false }) {
                        DownloadCustomCategoryIcon.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) },
                                leadingIcon = { Icon(option.glyph, contentDescription = null) },
                                onClick = { icon = option; iconMenu = false })
                        }
                    }
                }
                Text(folderName ?: if (destination == null) "Sem pasta própria" else "Pasta selecionada sem acesso confirmado")
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(enabled = !writing && !folderBusy, onClick = {
                        runCatching { picker.launch(null) }.onFailure { folderError = "Não foi possível abrir o seletor de pastas." }
                    }) { Text("Escolher pasta") }
                    if (destination != null) TextButton(enabled = !writing && !folderBusy, onClick = {
                        destination = null
                        folderError = ""
                    }) { Text("Usar padrão") }
                }
                if (existing) TextButton(enabled = !writing && !folderBusy, onClick = onRemove) { Text("Remover categoria") }
                if (folderError.isNotBlank() || saveError.isNotBlank()) Text(folderError.ifBlank { saveError }, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !writing && !folderBusy && title.isNotBlank() && validatedExtensions != null,
                onClick = { validatedExtensions?.let { onSave(category.copy(title = title.trim(), icon = icon, extensions = it, destination = destination)) } }) {
                Text("Salvar")
            }
        },
        dismissButton = { TextButton(enabled = !writing && !folderBusy, onClick = onDismiss) { Text("Cancelar") } },
    )
}
