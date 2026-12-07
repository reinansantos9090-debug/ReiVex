package com.reivex.browser.downloads

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun FavoriteFolderPicker(
    title: String,
    folders: List<BrowserFavoriteFolder>,
    includeAll: Boolean,
    onChoose: (String?) -> Unit,
    onClose: () -> Unit,
) {
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    BrowserAuxiliaryDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 300.dp)) {
                if (includeAll) item { TextButton(onClick = { onChoose(null) }, colors = actionColors) { Text("Todos") } }
                item { TextButton(onClick = { onChoose("") }, colors = actionColors) { Text("Sem pasta") } }
                items(folders.sortedBy { it.name.lowercase() }, key = { it.id }) { folder ->
                    TextButton(onClick = { onChoose(folder.id) }, colors = actionColors) { Text(folder.name) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose, colors = actionColors) { Text("Cancelar") } },
    )
}

@Composable
internal fun FavoriteFolderManager(
    folders: List<BrowserFavoriteFolder>,
    store: BrowserStartPageStore,
    onUpdate: () -> Unit,
    onClose: () -> Unit,
) {
    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
    var editing by remember { mutableStateOf<BrowserFavoriteFolder?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<BrowserFavoriteFolder?>(null) }
    val target = editing
    val removing = deleting
    when {
        creating || target != null -> {
            var name by remember(target) { mutableStateOf(target?.name.orEmpty()) }
            var failed by remember(target) { mutableStateOf(false) }
            fun cancel() { creating = false; editing = null }
            BrowserAuxiliaryDialog(
                onDismissRequest = ::cancel,
                title = { Text(if (target == null) "Nova pasta" else "Renomear pasta") },
                text = {
                    Column {
                        OutlinedTextField(
                            name, { name = it.take(64); failed = false }, label = { Text("Nome da pasta") },
                            singleLine = true, isError = failed,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                                focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                cursorColor = MaterialTheme.colorScheme.onSurface,
                            ),
                        )
                        if (failed) Text("Nome inválido, já utilizado ou limite de 40 pastas atingido.", color = MaterialTheme.colorScheme.error)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val ok = if (target == null) store.createFavoriteFolder(name) != null else store.renameFavoriteFolder(target.id, name)
                        if (ok) { onUpdate(); cancel() } else failed = true
                    }, colors = actionColors) { Text("Salvar") }
                },
                dismissButton = { TextButton(onClick = ::cancel, colors = actionColors) { Text("Cancelar") } },
            )
        }
        removing != null -> {
            var failed by remember(removing) { mutableStateOf(false) }
            BrowserAuxiliaryDialog(
                onDismissRequest = { deleting = null },
                title = { Text("Excluir pasta?") },
                text = {
                    Text(if (failed) "Não foi possível excluir a pasta."
                    else "A pasta “${removing.name}” será removida. Os favoritos permanecem em Sem pasta.")
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (store.deleteFavoriteFolder(removing.id)) { onUpdate(); deleting = null } else failed = true
                    }, colors = actionColors) { Text("Excluir pasta") }
                },
                dismissButton = { TextButton(onClick = { deleting = null }, colors = actionColors) { Text("Cancelar") } },
            )
        }
        else -> BrowserAuxiliaryDialog(
            onDismissRequest = onClose,
            title = { Text("Pastas de favoritos") },
            text = {
                if (folders.isEmpty()) Text("Nenhuma pasta criada.")
                else LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    items(folders.sortedBy { it.name.lowercase() }, key = { it.id }) { folder ->
                        Column(Modifier.fillMaxWidth()) {
                            Text(folder.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { editing = folder }, colors = actionColors) { Text("Renomear") }
                                TextButton(onClick = { deleting = folder }, colors = actionColors) { Text("Excluir") }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { creating = true }, colors = actionColors) { Text("Nova pasta") } },
            dismissButton = { TextButton(onClick = onClose, colors = actionColors) { Text("Fechar") } },
        )
    }
}
