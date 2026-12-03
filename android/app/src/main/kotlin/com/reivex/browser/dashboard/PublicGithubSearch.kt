package com.reivex.browser.dashboard

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.reivex.browser.github.GithubApi
import com.reivex.browser.github.GithubFailure
import com.reivex.browser.github.GithubRepo
import com.reivex.browser.github.GithubUrls
import com.reivex.browser.github.arrayObjects
import com.reivex.browser.projects.ProjectGithubFeed
import com.reivex.browser.projects.projectGithubLink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import okhttp3.HttpUrl

internal enum class PublicGithubSearchKind(val label: String, val endpoint: String, val feed: ProjectGithubFeed? = null) {
    REPOSITORIES("Repositórios", "repositories"),
    COMMITS("Commits", "commits", ProjectGithubFeed.COMMITS),
    PULLS("PRs", "issues", ProjectGithubFeed.PULLS),
    ISSUES("Issues", "issues", ProjectGithubFeed.ISSUES);

    fun url(raw: String, repoInput: String): HttpUrl? {
        val repo = if (this == REPOSITORIES) null else GithubRepo.parse(repoInput) ?: return null
        val term = raw.take(120).replace(Regex("[^\\p{L}\\p{N}_.#+ -]"), " ")
            .trim().replace(Regex("\\s+"), " ").takeIf { it.any(Char::isLetterOrDigit) } ?: return null
        val qualifiers = when (this) {
            REPOSITORIES -> "is:public"
            COMMITS -> "repo:${repo?.fullName}"
            PULLS -> "repo:${repo?.fullName} is:pr"
            ISSUES -> "repo:${repo?.fullName} is:issue"
        }
        return GithubUrls.api("search", endpoint).newBuilder()
            .addQueryParameter("q", "$qualifiers \"$term\"").addQueryParameter("per_page", "15").build()
    }
}

private data class GithubSearchItem(val title: String, val url: String)

@Composable
internal fun PublicGithubSearchDialog(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val browser = LocalUriHandler.current
    val api = remember { GithubApi() }
    var kind by remember { mutableStateOf(PublicGithubSearchKind.REPOSITORIES) }
    var text by remember { mutableStateOf("") }
    var repo by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<GithubSearchItem>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var partial by remember { mutableStateOf(false) }
    fun clear() { rows = null; error = null; partial = false }
    val endpoint = kind.url(text, repo)
    AlertDialog(onDismissRequest = onClose, title = { Text("Pesquisa pública do GitHub") }, text = {
        Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Só os termos digitados aqui vão para o GitHub. Não inclua dados privados.")
            Box {
                TextButton(onClick = { menu = true }, enabled = !busy) { Text(kind.label) }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    PublicGithubSearchKind.entries.forEach { option ->
                        DropdownMenuItem(text = { Text(option.label) }, onClick = { kind = option; menu = false; clear() })
                    }
                }
            }
            if (kind.feed != null) OutlinedTextField(repo, { repo = it.take(140); clear() }, enabled = !busy,
                label = { Text("Repositório público · dono/nome") }, singleLine = true)
            OutlinedTextField(text, { text = it.take(120); clear() }, enabled = !busy,
                label = { Text("Termo público") }, singleLine = true)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            rows?.let { found ->
                if (partial) Text("Amostra parcial de resultados, limitada a 15.")
                if (found.isEmpty()) Text("Nenhum resultado nesta busca.")
                found.forEach { item ->
                    TextButton(onClick = {
                        runCatching { browser.openUri(item.url) }.onFailure { error = "Não foi possível abrir o GitHub." }
                    }) { Text(item.title) }
                }
            }
        }
    }, confirmButton = {
        TextButton(enabled = endpoint != null && !busy, onClick = {
            val url = endpoint ?: return@TextButton
            val selected = kind
            val scopeRepo = GithubRepo.parse(repo)
            busy = true
            clear()
            scope.launch {
                try {
                    val response = api.json(url, null)
                    val items = response.arrayObjects("items").take(15)
                    rows = items.mapNotNull { row ->
                        val rawUrl = row.optString("html_url")
                        val target = if (selected.feed == null) {
                            val found = GithubRepo.projectLink(rawUrl)
                            GithubUrls.web(rawUrl)?.takeIf {
                                row.opt("private") == false && found?.fullName.equals(row.optString("full_name"), ignoreCase = true)
                            }
                        } else scopeRepo?.let { projectGithubLink(it, selected.feed, rawUrl) }
                        target ?: return@mapNotNull null
                        val title = when (selected) {
                            PublicGithubSearchKind.REPOSITORIES -> row.optString("full_name")
                            PublicGithubSearchKind.COMMITS -> row.optJSONObject("commit")?.optString("message")
                                .orEmpty().lineSequence().firstOrNull().orEmpty()
                            else -> "#${row.optLong("number")} · ${row.optString("title")}"
                        }
                        GithubSearchItem(title.trim().take(160).ifBlank { "Abrir no GitHub" }, target)
                    }.distinctBy(GithubSearchItem::url)
                    partial = response.optBoolean("incomplete_results", true) || response.optInt("total_count") > items.size
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = (e as? GithubFailure)?.message ?: "Pesquisa indisponível no momento." }
                finally { busy = false }
            }
        }) { Text("Pesquisar") }
    }, dismissButton = { TextButton(onClick = onClose) { Text("Fechar") } })
}
