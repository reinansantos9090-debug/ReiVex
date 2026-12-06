package com.reivex.browser.dashboard

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reivex.browser.downloads.BrowserStartPageStore
import com.reivex.browser.downloads.DownloadBrowserActivity
import com.reivex.browser.downloads.DownloadSnapshots
import com.reivex.browser.downloads.completedFileUri
import com.reivex.browser.projects.ProjectsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer

private data class SearchHit(
    val key: String, val category: String, val title: String, val description: String = "",
    val projectId: String? = null, val entryId: String? = null, val favoriteUrl: String? = null,
    val downloadId: String? = null,
)

private fun searchable(value: String): String =
    Normalizer.normalize(value.trim().lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

@Composable
internal fun ReiVexGlobalSearch(
    onBack: () -> Unit,
    onProject: (String, String?) -> Unit,
    onGitHub: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { ProjectsStore.get(context) }
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var category by rememberSaveable { mutableStateOf("Todos") }
    var showGithubSearch by rememberSaveable { mutableStateOf(false) }
    if (showGithubSearch) PublicGithubSearchDialog { showGithubSearch = false }
    BackHandler(onBack = onBack)
    LaunchedEffect(query, store) {
        hits = emptyList()
        error = null
        val typed = query.trim()
        if (typed.isEmpty()) { loading = false; return@LaunchedEffect }
        loading = true
        delay(180)
        try {
            val tokens = searchable(typed).split(Regex("\\s+")).filter(String::isNotBlank)
            val projects = store.search(typed, limit = 30).map {
                SearchHit("project:${it.projectId}:${it.entryId}", it.kind?.label ?: "Projetos", it.title,
                    it.description, projectId = it.projectId, entryId = it.entryId)
            }
            val other = withContext(Dispatchers.IO) {
                val bookmarks = BrowserStartPageStore(context).favorites().asSequence()
                    .filter { val title = searchable(it.title); tokens.all(title::contains) }
                    .take(20).map {
                        SearchHit("favorite:${it.url}", "Favoritos", it.title,
                            Uri.parse(it.url).host.orEmpty(), favoriteUrl = it.url)
                    }.toList()
                val files = DownloadSnapshots.items.value.asSequence()
                    .filter { row -> row.state == "COMPLETE" && tokens.all(searchable(row.name)::contains) }
                    .take(20).map { SearchHit("file:${it.id}", "Arquivos", it.name, downloadId = it.id) }.toList()
                bookmarks + files
            }
            hits = projects + other
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "Não foi possível consultar os dados locais." }
        finally { loading = false }
    }
    fun open(hit: SearchHit) {
        if (hit.projectId != null) { onProject(hit.projectId, hit.entryId); return }
        if (hit.favoriteUrl != null) {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(hit.favoriteUrl), context, DownloadBrowserActivity::class.java))
            }.onFailure { error = "Não foi possível abrir o favorito." }
        } else if (hit.downloadId != null) {
            scope.launch {
                val row = DownloadSnapshots.items.value.firstOrNull { it.id == hit.downloadId }
                if (row == null) { error = "O download saiu do histórico."; return@launch }
                val uri = withContext(Dispatchers.IO) { completedFileUri(context, row) }
                if (uri == null) { error = "O arquivo não está mais disponível."; return@launch }
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, row.json.optString("mime").ifBlank { "application/octet-stream" })
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }.onFailure { error = "Nenhum app conseguiu abrir esse arquivo." }
            }
        }
    }
    val categories = remember(hits) { listOf("Todos") + hits.map(SearchHit::category).distinct() }
    val visible = hits.filter { category == "Todos" || it.category == category || category !in categories }
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onBack) { Text("Voltar") }
        Text("Pesquisa global", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(value = query, onValueChange = { query = it.take(200); category = "Todos" },
            modifier = Modifier.fillMaxWidth(), label = { Text("Projetos, tarefas, favoritos e arquivos") }, singleLine = true)
        Text("A busca acima fica no aparelho. A pesquisa pública do GitHub é separada.")
        Row {
            TextButton(onClick = { showGithubSearch = true }) { Text("Pesquisar no GitHub") }
            TextButton(onClick = onGitHub) { Text("Abrir GitHub") }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
        if (categories.size > 1) {
            var menu by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { menu = true }) { Text(if (category in categories) category else "Todos") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    categories.forEach { name -> DropdownMenuItem(text = { Text(name) }, onClick = { category = name; menu = false }) }
                }
            }
        }
        if (!loading && query.isNotBlank() && visible.isEmpty() && error == null) Text("Nenhum resultado local.")
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(visible, key = SearchHit::key) { hit ->
                Card(onClick = { open(hit) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(hit.title, style = MaterialTheme.typography.titleMedium)
                        Text(hit.category + if (hit.description.isBlank()) "" else " · " + hit.description, maxLines = 2)
                    }
                }
            }
        }
    }
}
