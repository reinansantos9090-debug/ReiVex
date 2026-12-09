package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.reivex.browser.R
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexSectionLabel
import java.text.DateFormat
import java.util.Date

internal enum class BrowserLibrarySection { HISTORY, FAVORITES }

@Composable
internal fun BrowserLibraryScreen(
    section: BrowserLibrarySection,
    entries: List<BrowserStartLink>,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    onRemove: (BrowserStartLink) -> Unit,
    onEdit: (BrowserStartLink, String, String) -> Boolean,
    onClearHistory: (earliest: Long?) -> Unit,
    favoriteStore: BrowserStartPageStore? = null,
    onFavoritesChanged: () -> Unit = {},
) {
    val history = section == BrowserLibrarySection.HISTORY
    val app = LocalContext.current.applicationContext
    val foldersFirst = remember(app) { BrowserMaintenancePreferences(app).favoriteFoldersFirst() }
    var query by rememberSaveable(section) { mutableStateOf("") }
    var clear by remember { mutableStateOf(false) }
    var lastDayOnly by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf<BrowserStartLink?>(null) }
    var folders by remember(favoriteStore) { mutableStateOf(favoriteStore?.favoriteFolders().orEmpty()) }
    var folderFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var chooseFilter by remember { mutableStateOf(false) }
    var manageFolders by remember { mutableStateOf(false) }
    var move by remember { mutableStateOf<BrowserStartLink?>(null) }
    val folderNames = remember(folders) { folders.associate { it.id to it.name } }
    fun refreshFolders() {
        folders = favoriteStore?.favoriteFolders().orEmpty()
        if (folderFilter != null && folderFilter != "" && folders.none { it.id == folderFilter }) folderFilter = null
        onFavoritesChanged()
    }
    val displayed = remember(entries, query, folderFilter, folderNames) {
        val term = query.trim()
        entries.filter { entry ->
            val folder = entry.folderId?.takeIf { it in folderNames }
            val categoryMatches = history || folderFilter == null || (folder ?: "") == folderFilter
            categoryMatches && (term.isEmpty() || entry.title.contains(term, true) ||
                entry.url.contains(term, true) || folderNames[folder]?.contains(term, true) == true)
        }
    }
    val leadingFolders = remember(folders, folderFilter, history, foldersFirst, query) {
        BrowserFavoriteRows.leadingFolders(folders, foldersFirst, history, folderFilter, query)
    }
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    val historyGroups = remember(displayed, history) {
        if (!history) emptyMap() else {
            val dayFormat = DateFormat.getDateInstance(DateFormat.LONG)
            displayed.groupBy { link ->
                link.visitedAtMillis?.let { dayFormat.format(Date(it)) } ?: "Sem data"
            }
        }
    }
    BackHandler(onBack = onBack)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            VexScreenHeader(
                title = if (history) "Histórico" else "Favoritos",
                subtitle = if (history) "Páginas abertas no navegador normal." else "Suas páginas salvas e pastas.",
                onBack = onBack,
            ) {
                if (history && entries.isNotEmpty()) TextButton(
                    onClick = { lastDayOnly = false; clear = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                ) {
                    Text("Limpar")
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text(if (history) "Pesquisar no histórico" else "Pesquisar favoritos") },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MaterialTheme.colorScheme.primary,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                    focusedLabelColor = MaterialTheme.colorScheme.primary,
                    cursorColor = MaterialTheme.colorScheme.primary,
                ),
            )
            if (!history && favoriteStore != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        TextButton(
                            onClick = { chooseFilter = true },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                        ) {
                            Text(folderNames[folderFilter] ?: if (folderFilter == "") "Sem pasta" else "Todos", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    TextButton(
                        onClick = { manageFolders = true },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                    ) { Text("Pastas") }
                }
            }
            if (displayed.isEmpty() && leadingFolders.isEmpty()) {
                VexEmptyState(
                    title = if (query.isNotBlank()) "Nenhum resultado" else if (history) "Histórico vazio" else "Sem favoritos nesta pasta",
                    message = if (query.isNotBlank()) "Tente outro nome ou endereço." else if (history) "Nenhuma página foi registrada."
                        else "Salve uma página ou escolha outra pasta.",
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            } else LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (history) {
                    historyGroups.forEach { (day, links) ->
                        item(key = "day:$day") {
                            VexSectionLabel(day, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                        }
                        items(links, key = { "history:${it.url}:${it.visitedAtMillis}" }) { link ->
                            BrowserLibraryRow(link, true, favoriteStore, folderNames, date,
                                onOpen = onOpen, onRemove = onRemove, onEdit = { edit = it }, onMove = { move = it })
                        }
                    }
                } else {
                    if (leadingFolders.isNotEmpty()) {
                        item(key = "favorite-folders-heading") {
                            VexSectionLabel(
                                stringResource(R.string.browser35_favorites_folders),
                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                            )
                        }
                        items(leadingFolders, key = { "favorite-folder:${it.id}" }) { folder ->
                            ListItem(
                                headlineContent = { Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                leadingContent = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                                modifier = Modifier.clickable {
                                    // A folder matched by a name search should open its
                                    // full contents, including pages with different names.
                                    query = ""
                                    folderFilter = folder.id
                                },
                            )
                        }
                    }
                    if (displayed.isNotEmpty()) item(key = "favorite-heading") {
                        VexSectionLabel("Páginas salvas", modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
                    }
                    items(displayed, key = { "favorite:${it.url}" }) { link ->
                        BrowserLibraryRow(link, false, favoriteStore, folderNames, date,
                            onOpen = onOpen, onRemove = onRemove, onEdit = { edit = it }, onMove = { move = it })
                    }
                }
            }
        }
    }
    if (chooseFilter) FavoriteFolderPicker(
        title = "Filtrar favoritos", folders = folders, includeAll = true,
        onClose = { chooseFilter = false },
        onChoose = { folderFilter = it; chooseFilter = false },
    )
    val moving = move
    if (moving != null && favoriteStore != null) FavoriteFolderPicker(
        title = "Mover favorito", folders = folders, includeAll = false, onClose = { move = null },
        onChoose = { id ->
            if (favoriteStore.moveFavorite(moving.url, id?.ifBlank { null })) refreshFolders()
            move = null
        },
    )
    if (manageFolders && favoriteStore != null) FavoriteFolderManager(
        folders, favoriteStore, onUpdate = ::refreshFolders, onClose = { manageFolders = false },
    )
    if (clear) VexAlertDialog(
        onDismissRequest = { clear = false },
        title = { Text("Limpar histórico?") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = !lastDayOnly, onClick = { lastDayOnly = false },
                        colors = RadioButtonDefaults.colors(selectedColor = MaterialTheme.colorScheme.primary),
                    )
                    Text("Todo o histórico")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(
                        selected = lastDayOnly, onClick = { lastDayOnly = true },
                        colors = RadioButtonDefaults.colors(selectedColor = MaterialTheme.colorScheme.primary),
                    )
                    Text("Últimas 24 horas")
                }
                if (lastDayOnly) Text("Registros sem data são mantidos.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                clear = false
                onClearHistory(if (lastDayOnly) System.currentTimeMillis() - 86_400_000L else null)
            }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Limpar") }
        },
        dismissButton = { TextButton(onClick = { clear = false }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Cancelar") } },
    )
    val item = edit
    if (item != null) {
        var title by remember(item) { mutableStateOf(item.title) }
        var url by remember(item) { mutableStateOf(item.url) }
        var error by remember(item) { mutableStateOf(false) }
        VexAlertDialog(
            onDismissRequest = { edit = null },
            title = { Text("Editar favorito") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        title, { title = it }, label = { Text("Nome") }, singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            focusedLabelColor = MaterialTheme.colorScheme.primary,
                            cursorColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                    OutlinedTextField(
                        url, { url = it; error = false }, label = { Text("Endereço HTTP ou HTTPS") },
                        singleLine = true, isError = error,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            focusedLabelColor = MaterialTheme.colorScheme.primary,
                            cursorColor = MaterialTheme.colorScheme.primary,
                        ),
                    )
                    if (error) Text("Endereço inválido ou já salvo.", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { if (onEdit(item, url, title)) edit = null else error = true },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                ) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = { edit = null }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun BrowserLibraryRow(
    link: BrowserStartLink,
    history: Boolean,
    favoriteStore: BrowserStartPageStore?,
    folderNames: Map<String, String>,
    date: DateFormat,
    onOpen: (String) -> Unit,
    onRemove: (BrowserStartLink) -> Unit,
    onEdit: (BrowserStartLink) -> Unit,
    onMove: (BrowserStartLink) -> Unit,
) {
    var options by remember(link.url) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.weight(1f).heightIn(min = 64.dp).clickable { onOpen(link.url) }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!history && favoriteStore != null) {
                val favicon = rememberBrowserFavicon(link.url, favoriteStore)
                if (favicon != null) Image(favicon.asImageBitmap(), null, Modifier.size(22.dp))
                else Icon(Icons.Outlined.StarBorder, null, Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(link.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge)
                Text(link.url, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val folderName = folderNames[link.folderId]
                if (!history && folderName != null) Text(folderName, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (history) Text(
                    link.visitedAtMillis?.let { date.format(Date(it)) } ?: "Data não registrada",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Box {
            IconButton(onClick = { options = true }) { Icon(Icons.Outlined.MoreVert, "Opções de ${link.title}") }
            BrowserAuxiliaryMenu(expanded = options, onDismissRequest = { options = false }) {
                if (!history) DropdownMenuItem(text = { Text("Editar") },
                    onClick = { options = false; onEdit(link) })
                if (!history && favoriteStore != null) DropdownMenuItem(
                    text = { Text("Mover para pasta") }, onClick = { options = false; onMove(link) },
                )
                DropdownMenuItem(text = { Text("Remover") }, onClick = { options = false; onRemove(link) })
            }
        }
    }
}
