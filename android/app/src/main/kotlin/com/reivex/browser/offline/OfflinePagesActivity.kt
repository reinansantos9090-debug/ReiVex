package com.reivex.browser.offline

import com.reivex.browser.ui.components.VexAlertDialog
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.components.VexSectionLabel
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import java.io.ByteArrayInputStream
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OfflinePagesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val workspace = intent.getStringExtra(WORKSPACE)?.takeIf { it.length in 1..128 } ?: run { finish(); return }
        val pageId = intent.getStringExtra(PAGE_ID)?.takeIf { it.matches(Regex("[0-9a-f]{32}")) }
        val onRefreshSelection: ((String) -> Unit)? =
            if (OfflinePageRefreshContract.isRefreshResultEnabled(intent)) {
                { selectedId ->
                    setResult(Activity.RESULT_OK, OfflinePageRefreshContract.selectionResult(workspace, selectedId))
                    finish()
                }
            } else null
        setContent {
            ReiVexComposeTheme {
                Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    val store = remember(workspace) { browserOfflineStore(this, workspace) }
                    OfflinePages(store, workspace, pageId, onBack = ::finish,
                        onRefreshSelection = onRefreshSelection,
                        refreshSource = OfflinePage::sourceUrl,
                        versionGroup = { page, copies ->
                            val root = page.lineageId ?: page.id
                            copies.filter { (it.lineageId ?: it.id) == root }
                        })
                }
            }
        }
    }

    internal companion object {
        private const val WORKSPACE = "offline.workspace"
        private const val PAGE_ID = "offline.page-id"
        fun intent(context: Context, workspace: String, pageId: String? = null) =
            Intent(context, OfflinePagesActivity::class.java).putExtra(WORKSPACE, workspace)
                .putExtra(PAGE_ID, pageId)
    }
}

@Composable
private fun OfflinePages(
    store: BrowserOfflineStore,
    workspace: String,
    startPageId: String?,
    onBack: () -> Unit,
    onRefreshSelection: ((String) -> Unit)?,
    refreshSource: (OfflinePage) -> String?,
    versionGroup: (OfflinePage, List<OfflinePage>) -> List<OfflinePage>,
) {
    var updates by remember(workspace) { mutableIntStateOf(0) }
    var remove by remember(workspace) { mutableStateOf<OfflinePage?>(null) }
    var confirmed by remember(workspace) { mutableStateOf<OfflinePage?>(null) }
    var preview by remember(workspace) { mutableStateOf<OfflinePage?>(null) }
    var editing by remember(workspace) { mutableStateOf<OfflinePage?>(null) }
    var refresh by remember(workspace) { mutableStateOf<OfflinePage?>(null) }
    var showVersions by remember(workspace) { mutableStateOf<OfflinePage?>(null) }
    var message by remember(workspace) { mutableStateOf<String?>(null) }
    var query by remember(workspace) { mutableStateOf("") }
    var collectionFilter by remember(workspace) { mutableStateOf<String?>(null) }
    var folderSelection by remember(workspace) { mutableStateOf<List<String>>(emptyList()) }
    var unreadOnly by remember(workspace) { mutableStateOf(false) }
    var collectionMenu by remember(workspace) { mutableStateOf(false) }
    var quotaMenu by remember(workspace) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var initialPageHandled by androidx.compose.runtime.saveable.rememberSaveable(workspace, startPageId) {
        mutableStateOf(startPageId == null)
    }
    val pages by produceState<List<OfflinePage>?>(null, workspace, updates) {
        val result = withContext(Dispatchers.IO) { runCatching { store.list() } }
        value = result.getOrDefault(emptyList())
        if (result.isFailure) message = "Não foi possível ler a biblioteca offline."
    }
    LaunchedEffect(pages, initialPageHandled) {
        if (initialPageHandled) return@LaunchedEffect
        val current = pages ?: return@LaunchedEffect
        initialPageHandled = true
        preview = current.firstOrNull { it.id == startPageId }
        if (preview == null) message = "Esta página não está disponível na biblioteca deste perfil."
    }
    refresh?.let { page ->
        if (onRefreshSelection != null) refreshSource(page)?.let { source ->
            OfflineRefreshDialog(
                source = source,
                onConfirm = {
                    refresh = null
                    val selected = pages?.firstOrNull { it.id == page.id }
                    if (selected != null && refreshSource(selected) == source) onRefreshSelection(selected.id)
                    else message = "A cópia não está mais disponível neste perfil."
                },
                onDismiss = { refresh = null },
            )
        }
    }
    showVersions?.let { page ->
        OfflineVersionsDialog(page, versionGroup(page, pages.orEmpty()), onSelect = {
            showVersions = null
            preview = it
        }, onDismiss = { showVersions = null })
    }
    val usage by produceState<OfflineStorageUsage?>(null, workspace, updates) {
        value = withContext(Dispatchers.IO) { runCatching { store.usage() }.getOrNull() }
    }
    // Invalidate stale results after a library mutation, but never start another scan without a tap.
    var duplicateScan by remember(workspace, updates) { mutableIntStateOf(0) }
    var duplicateResult by remember(workspace, updates) { mutableStateOf<OfflineDuplicateScanResult?>(null) }
    var duplicateScanFailed by remember(workspace, updates) { mutableStateOf(false) }
    var showDuplicateGroups by remember(workspace, updates) { mutableStateOf(true) }
    val scanningDuplicates = duplicateScan > 0 && duplicateResult == null && !duplicateScanFailed
    LaunchedEffect(workspace, updates, duplicateScan) {
        if (duplicateScan == 0) return@LaunchedEffect
        try {
            duplicateResult = withContext(Dispatchers.IO) { store.scanDuplicatePages { ensureActive() } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            duplicateScanFailed = true
        }
    }
    val collections = remember(pages) { pages.orEmpty().map { it.collection }.distinct().sorted() }
    val appliedCollection = collectionFilter?.takeIf(collections::contains)
    val currentFolder = remember(appliedCollection, folderSelection) {
        appliedCollection?.let { OfflineFolderPathPolicy.create(it, folderSelection) }
    }
    val childFolders = remember(pages, currentFolder) {
        if (currentFolder == null) emptyList() else pages.orEmpty().asSequence()
            .mapNotNull { OfflineFolderPathPolicy.create(it.collection, it.folderComponents) }
            .filter { OfflineFolderPathPolicy.isDescendant(currentFolder, it) }
            .map { it.components[currentFolder.components.size] }.distinct().sorted().toList()
    }
    val visiblePages by produceState<List<OfflinePage>?>(null, pages, query, currentFolder, unreadOnly) {
        val current = pages ?: run { value = null; return@produceState }
        val needle = OfflineSearchText.normalize(query)
        val selectedPages = current.filter { page ->
            (!unreadOnly || !page.isRead) && (currentFolder == null ||
                OfflineFolderPathPolicy.create(page.collection, page.folderComponents)?.let { candidate ->
                    OfflineFolderPathPolicy.contains(currentFolder, candidate) &&
                        (needle.isNotBlank() || currentFolder.components == candidate.components)
                } == true)
        }
        if (needle.isBlank()) { value = selectedPages; return@produceState }
        value = null
        delay(180)
        value = withContext(Dispatchers.IO) {
            selectedPages.filter { page ->
                ensureActive()
                OfflineSearchText.normalize(
                    listOf(page.title, page.site, page.collection, page.tags.joinToString(" "), page.notes,
                        page.folderComponents.joinToString(" "))
                        .joinToString(" "),
                ).contains(needle) || store.searchText(page.id).contains(needle)
            }
        }
    }
    LaunchedEffect(confirmed?.id) {
        val selected = confirmed ?: return@LaunchedEffect
        val done = withContext(Dispatchers.IO) { runCatching { store.delete(selected.id) }.getOrDefault(false) }
        if (!done) message = "Não foi possível excluir esta página."
        updates++
        confirmed = null
    }
    preview?.let { page ->
        BackHandler { preview = null }
        OfflinePreview(page, store) { preview = null }
    } ?: Column(Modifier.fillMaxSize()) {
        VexScreenHeader("Biblioteca offline", "Páginas guardadas neste perfil", onBack = onBack)
        Column(Modifier.padding(horizontal = 16.dp)) {
            OfflineCollectionTransfer(store, appliedCollection, !pages.isNullOrEmpty(), onImported = { updates++ })
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 20.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    VexSectionLabel("Armazenamento", "Páginas deste perfil, disponíveis sem internet.")
                    Text("Vídeos e recursos não salvos podem ficar indisponíveis offline.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(usage?.let { "${it.pageCount} páginas · ${formatOfflineBytes(it.usedBytes)} de ${formatOfflineBytes(it.ceilingBytes)}" }
                            ?: "Calculando espaço usado…", Modifier.weight(1f).padding(top = 12.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Box {
                            TextButton(onClick = { quotaMenu = true }) { Text("Limite") }
                            DropdownMenu(expanded = quotaMenu, onDismissRequest = { quotaMenu = false }) {
                                BrowserOfflineStore.STORAGE_CEILING_OPTIONS.forEach { bytes ->
                                    DropdownMenuItem(text = { Text("${bytes / (1024 * 1024)} MB") }, onClick = {
                                        quotaMenu = false
                                        scope.launch {
                                            val saved = withContext(Dispatchers.IO) { store.setStorageCeiling(bytes) }
                                            if (saved) updates++ else message = "Não foi possível salvar o limite deste perfil."
                                        }
                                    })
                                }
                            }
                        }
                    }
                    Text("Reduzir o limite não apaga páginas; pode impedir novas cópias até liberar espaço.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!pages.isNullOrEmpty()) TextButton(
                        onClick = {
                            duplicateResult = null
                            duplicateScanFailed = false
                            showDuplicateGroups = true
                            duplicateScan++
                        },
                        enabled = !scanningDuplicates,
                    ) { Text(if (scanningDuplicates) "Comparando cópias…" else "Buscar páginas duplicadas") }
                    if (duplicateScanFailed) Text("Não foi possível comparar as cópias. Tente novamente.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    duplicateResult?.let { result ->
                        Text("Páginas com texto comparável: ${result.comparableCount}",
                            style = MaterialTheme.typography.bodySmall)
                        Text("Sem texto suficiente ou legível: ${result.unavailableCount}",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (result.groups.isEmpty()) {
                            val outcome = when {
                                result.comparableCount > 0 -> "Nenhuma cópia com o mesmo texto foi encontrada entre as páginas comparáveis."
                                result.unavailableCount > 0 -> "Nenhuma página tinha texto suficiente para a comparação."
                                else -> "Não há páginas salvas para comparar."
                            }
                            Text(outcome, style = MaterialTheme.typography.bodySmall)
                        } else {
                            val count = result.groups.size
                            Text("Possíveis páginas repetidas · $count ${if (count == 1) "grupo" else "grupos"}",
                                Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
                            Text("Compare estas cópias antes de excluir. Nada é removido automaticamente.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { showDuplicateGroups = !showDuplicateGroups }) {
                                Text(if (showDuplicateGroups) "Ocultar grupos" else "Mostrar grupos")
                            }
                        }
                    }
                }
                message?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error) }
            }
            if (showDuplicateGroups) duplicateResult?.groups?.forEach { group ->
                item(key = "duplicate-group:${group.first().id}") {
                    Text("${group.size} cópias com o mesmo texto comparável",
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
                }
                items(group, key = { "duplicate-page:${it.id}" }) { candidate ->
                    TextButton(onClick = { preview = candidate }, modifier = Modifier.padding(horizontal = 16.dp)) {
                        Text(listOf(candidate.title, candidate.site).filter(String::isNotBlank).joinToString(" · "), maxLines = 2)
                    }
                }
            }
            when {
                pages == null -> item { CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp)) }
                else -> {
                    val current = pages.orEmpty()
                    if (current.isNotEmpty()) item(key = "search") {
                        VexSectionLabel("Buscar no conteúdo", modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                        OutlinedTextField(value = query, onValueChange = { query = it.take(120) },
                            label = { Text("Procurar títulos e conteúdo") }, singleLine = true,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MaterialTheme.colorScheme.primary,
                                unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                                focusedLabelColor = MaterialTheme.colorScheme.primary,
                                cursorColor = MaterialTheme.colorScheme.primary,
                            ),
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
                        Text("Busca em páginas salvas, coleções, tags e anotações.",
                            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(Modifier.weight(1f)) {
                                TextButton(onClick = { collectionMenu = true }, enabled = collections.isNotEmpty()) {
                                    Text(appliedCollection ?: "Todas as coleções", maxLines = 1,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                }
                                DropdownMenu(expanded = collectionMenu, onDismissRequest = { collectionMenu = false }) {
                                    DropdownMenuItem(text = { Text("Todas as coleções") }, leadingIcon = { Icon(Icons.Rounded.CollectionsBookmark, contentDescription = null) },
                                        onClick = { collectionMenu = false; collectionFilter = null; folderSelection = emptyList() })
                                    collections.forEach { name ->
                                        DropdownMenuItem(text = { Text(name, maxLines = 1) },
                                            onClick = { collectionMenu = false; collectionFilter = name; folderSelection = emptyList() })
                                    }
                                }
                            }
                            FilterChip(selected = unreadOnly, onClick = { unreadOnly = !unreadOnly }, label = { Text("Não lidas") })
                        }
                    }
                    if (currentFolder != null) {
                        if (currentFolder.components.isNotEmpty()) item(key = "offline-folder-parent") {
                            Column(Modifier.padding(horizontal = 16.dp)) {
                                Text(OfflineFolderPathPolicy.breadcrumb(currentFolder), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = {
                                    folderSelection = OfflineFolderPathPolicy.navigateUp(currentFolder)?.components.orEmpty()
                                }) { Text("Voltar uma pasta") }
                            }
                        }
                        if (query.isBlank()) items(childFolders, key = { "folder:$it" }) { name ->
                            TextButton(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                                onClick = { folderSelection = currentFolder.components + name },
                            ) { Text("Pasta: $name") }
                        }
                    }
                    when (val results = visiblePages) {
                        null -> item { CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp)) }
                        else -> {
                            if (results.isNotEmpty()) item(key = "saved-pages-heading") {
                                VexSectionLabel("Páginas salvas", "${results.size} ${if (results.size == 1) "página" else "páginas"}",
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                            }
                            if (current.isNotEmpty() && results.isEmpty() && (childFolders.isEmpty() || query.isNotBlank())) item {
                                VexEmptyState("Nenhum resultado", "Tente outro termo ou altere os filtros.", Modifier.padding(horizontal = 16.dp))
                            }
                            if (current.isEmpty()) item {
                                VexEmptyState(
                                    "Sua biblioteca está vazia",
                                    "Abra uma página no navegador e escolha Salvar para ler offline.",
                                    Modifier.padding(horizontal = 16.dp),
                                )
                            }
                            items(results, key = { it.id }) { page ->
                                var actionsOpen by remember(page.id) { mutableStateOf(false) }
                                val day = java.text.DateFormat.getDateInstance().format(Date(page.savedAt))
                                ListItem(
                                    headlineContent = { Text(page.title, maxLines = 2) },
                                    supportingContent = {
                                        Column {
                                            Text(listOf(page.site, page.collection, day, if (page.isRead) "Lida" else "Não lida", formatOfflineBytes(page.bytes))
                                                .filter(String::isNotBlank).joinToString(" · "))
                                            if (page.folderComponents.isNotEmpty()) Text(page.folderComponents.joinToString(" › "),
                                                style = MaterialTheme.typography.bodySmall)
                                            if (page.tags.isNotEmpty()) Text(page.tags.joinToString(" · "),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            if (page.notes.isNotBlank()) Text(page.notes, maxLines = 2,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    },
                                    trailingContent = {
                                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                            TextButton(onClick = { preview = page }) { Text("Ler") }
                                            Box {
                                                IconButton(onClick = { actionsOpen = true }) {
                                                    Icon(Icons.Outlined.MoreVert, "Opções de ${page.title}")
                                                }
                                                DropdownMenu(expanded = actionsOpen, onDismissRequest = { actionsOpen = false }) {
                                                    DropdownMenuItem(
                                                        text = { Text(if (page.isRead) "Marcar como não lida" else "Marcar como lida") },
                                                        onClick = {
                                                            actionsOpen = false
                                                            scope.launch {
                                                                val ok = withContext(Dispatchers.IO) { store.setRead(page.id, !page.isRead) }
                                                                if (ok) updates++ else message = "Não foi possível atualizar o estado de leitura."
                                                            }
                                                        },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Editar coleção, pasta, tags e nota") }, leadingIcon = { Icon(Icons.Rounded.EditNote, contentDescription = null) },
                                                        onClick = { actionsOpen = false; editing = page },
                                                    )
                                                    DropdownMenuItem(
                                                        text = { Text("Ler sem internet") }, leadingIcon = { Icon(Icons.Rounded.OfflinePin, contentDescription = null) },
                                                        onClick = { actionsOpen = false; preview = page },
                                                    )
                                                    if (onRefreshSelection != null && refreshSource(page) != null) {
                                                        DropdownMenuItem(
                                                            text = { Text("Atualizar página salva") }, leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                                                            onClick = { actionsOpen = false; refresh = page },
                                                        )
                                                    }
                                                    if (versionGroup(page, current).size > 1) {
                                                        DropdownMenuItem(
                                                            text = { Text("Ver versões salvas") }, leadingIcon = { Icon(Icons.Rounded.History, contentDescription = null) },
                                                            onClick = { actionsOpen = false; showVersions = page },
                                                        )
                                                    }
                                                    DropdownMenuItem(
                                                        text = { Text("Excluir") },
                                                        leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                                                        onClick = { actionsOpen = false; remove = page },
                                                    )
                                                }
                                            }
                                        }
                                    },
                                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                                    modifier = Modifier.fillMaxWidth().clickable { preview = page },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    editing?.let { page ->
        var collection by remember(page.id) { mutableStateOf(page.collection) }
        var folderText by remember(page.id) { mutableStateOf(page.folderComponents.joinToString(" / ")) }
        val folderPath = OfflineFolderPathPolicy.create(
            collection.trim().ifBlank { "Salvos" },
            if (folderText.isBlank()) emptyList() else folderText.split('/').map(String::trim),
        )
        var tags by remember(page.id) { mutableStateOf(page.tags.joinToString(", ")) }
        var notes by remember(page.id) { mutableStateOf(page.notes) }
        VexAlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Detalhes da página") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(collection, { collection = it.take(80) }, label = { Text("Coleção") }, singleLine = true)
                    OutlinedTextField(folderText, { folderText = it.take(1024) },
                        label = { Text("Pasta (opcional)") }, supportingText = { Text("Ex.: Estudos / Android. Deixe vazio para usar a raiz.") },
                        isError = folderPath == null, singleLine = true)
                    OutlinedTextField(tags, { tags = it.take(400) }, label = { Text("Tags, separadas por vírgula") }, singleLine = true)
                    OutlinedTextField(notes, { notes = it.take(1000) }, label = { Text("Nota") }, minLines = 2, maxLines = 4)
                }
            },
            confirmButton = {
                TextButton(enabled = folderPath != null, onClick = {
                    val folders = folderPath?.components ?: return@TextButton
                    editing = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            store.updateDetails(page.id, collection, tags.split(',').map(String::trim), notes, folders)
                        }
                        if (ok) updates++ else message = "Não foi possível salvar os detalhes."
                    }
                }) { Text("Salvar") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancelar") } },
        )
    }
    remove?.let { page ->
        VexAlertDialog(onDismissRequest = { remove = null }, title = { Text("Excluir página salva?") },
            text = { Text("A cópia offline de ${page.title} será apagada deste perfil.") },
            confirmButton = { TextButton(onClick = { remove = null; confirmed = page }) { Text("Excluir") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Cancelar") } })
    }
}

private fun formatOfflineBytes(bytes: Long): String =
    if (bytes < 1024 * 1024) "${bytes / 1024} KB" else "${bytes / (1024 * 1024)} MB"

@Composable
private fun OfflinePreview(page: OfflinePage, store: BrowserOfflineStore, onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var marking by remember(store, page.id) { mutableStateOf(false) }
    if (marking && page.isArticle) {
        BackHandler { marking = false }
        OfflineArticleMarkingScreen(page, store, onBack = { marking = false })
        return
    }
    var failed by remember(page.id) { mutableStateOf(false) }
    val uri by produceState<Uri?>(null, page.id) {
        val file = withContext(Dispatchers.IO) { runCatching { store.file(page.id) }.getOrNull() }
        if (file == null) {
            failed = true
        } else {
            val grant = OfflinePageProvider.issue(context.packageName, file)
            value = grant
            awaitDispose { OfflinePageProvider.revoke(context.packageName, grant) }
        }
    }
    Column(Modifier.fillMaxSize()) {
        VexScreenHeader(page.title, "Cópia local", onBack = onBack) {
            if (page.isArticle) TextButton(onClick = { marking = true }) { Text("Destaques") }
        }
        val grant = uri
        when {
            failed -> Text("Não foi possível abrir a cópia neste WebView.", Modifier.padding(16.dp))
            grant == null -> CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp))
            else -> {
                val renderer = remember(page.id) { com.reivex.browser.downloads.BrowserRendererLifetime() }
                AndroidView(factory = { activity ->
                    WebView(activity).apply {
                        settings.javaScriptEnabled = false
                        settings.domStorageEnabled = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = true
                        settings.blockNetworkLoads = true
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                !request.isForMainFrame || request.url != grant
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                if (request.isForMainFrame && request.url == grant) return null
                                return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(),
                                    ByteArrayInputStream(byteArrayOf()))
                            }
                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame) failed = true
                            }
                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                if (renderer.onGone()) {
                                    com.reivex.browser.downloads.destroyExitedBrowserView(view)
                                    failed = true
                                }
                                return true
                            }
                        }
                        loadUrl(grant.toString())
                    }
                }, modifier = Modifier.weight(1f).fillMaxWidth(), onRelease = {
                    if (!renderer.gone) {
                        it.stopLoading()
                        it.destroy()
                    }
                })
            }
        }
    }
}
