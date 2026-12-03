package com.reivex.browser.updates

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.reivex.browser.github.GithubApi
import com.reivex.browser.github.GithubFailure
import com.reivex.browser.github.GithubRepo
import com.reivex.browser.github.GithubUrls
import com.reivex.browser.github.arrayObjects
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private data class ComparedCommit(val sha: String?, val summary: String)
private data class Comparison(val total: Int, val commits: List<ComparedCommit>, val web: String?)
private data class RelatedPull(val number: Long, val title: String, val url: String)

@Composable
internal fun ReleaseComparisonDialog(status: ReleaseStatus, head: ProjectRelease, onClose: () -> Unit) {
    val alternatives = status.releases.filterNot { it.tag == head.tag }.distinctBy(ProjectRelease::tag)
    var baseTag by rememberSaveable(status.source.id, head.id) { mutableStateOf(alternatives.firstOrNull()?.tag.orEmpty()) }
    val base = alternatives.firstOrNull { it.tag == baseTag }
    var showTags by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Comparison?>(null) }
    var related by remember { mutableStateOf<List<RelatedPull>?>(null) }
    var relatedBusy by remember { mutableStateOf(false) }
    var relatedCoverage by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val api = remember { GithubApi() }
    val scope = rememberCoroutineScope()
    val browser = LocalUriHandler.current

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Comparar versões") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Destino: ${head.tag}")
                Box {
                    OutlinedButton(onClick = { showTags = true }, enabled = !loading && !relatedBusy && alternatives.isNotEmpty()) {
                        Text(if (base == null) "Selecione a versão base" else "Base: ${base.tag}")
                    }
                    DropdownMenu(expanded = showTags, onDismissRequest = { showTags = false }) {
                        alternatives.forEach { candidate ->
                            DropdownMenuItem(text = { Text(candidate.tag) }, onClick = {
                                showTags = false
                                baseTag = candidate.tag
                                result = null
                                related = null
                                relatedCoverage = null
                                failure = null
                            })
                        }
                    }
                }
                if (base != null) {
                    Text("Notas · ${base.tag}", style = MaterialTheme.typography.titleSmall)
                    Text(base.notes.ifBlank { "Sem notas publicadas." })
                    Text("Notas · ${head.tag}", style = MaterialTheme.typography.titleSmall)
                    Text(head.notes.ifBlank { "Sem notas publicadas." })
                }
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                result?.let { comparison ->
                    Text("${comparison.total} commits informados pelo GitHub", style = MaterialTheme.typography.titleSmall)
                    comparison.commits.forEach { Text(it.summary) }
                    if (comparison.total > comparison.commits.size) Text("Prévia parcial. Consulte a comparação completa no GitHub.")
                    comparison.web?.let { url ->
                        TextButton(onClick = {
                            runCatching { browser.openUri(url) }.onFailure { failure = "Não foi possível abrir o GitHub." }
                        }) { Text("Abrir comparação oficial") }
                    }
                    val targets = releasePrTargets(comparison.commits.map { it.sha })
                    if (targets.isNotEmpty() && related == null) TextButton(enabled = !relatedBusy, onClick = {
                        scope.launch {
                            relatedBusy = true
                            failure = null
                            try {
                                val repo = GithubRepo.parse(status.source.repository) ?: error("Invalid repository")
                                val prList = linkedMapOf<Long, RelatedPull>()
                                var partial = comparison.total > targets.size
                                for (sha in targets) {
                                    val endpoint = GithubUrls.api("repos", repo.owner, repo.name, "commits", sha, "pulls")
                                        .newBuilder().addQueryParameter("per_page", "10").build()
                                    val page = api.page(endpoint, null)
                                    if (page.next != null) partial = true
                                    for (row in page.items) {
                                        val number = row.optLong("number", 0)
                                        if (number <= 0 || !row.optJSONObject("base")
                                                ?.optJSONObject("repo")?.optString("full_name")
                                                .equals(repo.fullName, ignoreCase = true)) continue
                                        val url = GithubUrls.web(row.optString("html_url")) ?: continue
                                        prList.putIfAbsent(number, RelatedPull(number, row.optString("title").take(180), url))
                                    }
                                }
                                related = prList.values.take(15)
                                relatedCoverage = if (partial || prList.size > 15) {
                                    "Amostra de ${targets.size} commits; pode haver outras PRs."
                                } else "Commits consultados: ${targets.size}."
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) {
                                failure = if (e is GithubFailure) e.message else "Não foi possível consultar as PRs relacionadas."
                            } finally { relatedBusy = false }
                        }
                    }) { Text("Consultar PRs de até ${targets.size} commits") }
                    if (relatedBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    related?.let { pulls ->
                        relatedCoverage?.let { Text(it) }
                        if (pulls.isEmpty()) Text("Nenhuma PR encontrada nos commits consultados.")
                        pulls.forEach { pull ->
                            TextButton(onClick = {
                                runCatching { browser.openUri(pull.url) }.onFailure { failure = "Não foi possível abrir o GitHub." }
                            }) { Text("#${pull.number} · ${pull.title}") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = base != null && !loading && !relatedBusy, onClick = {
                val chosen = base ?: return@TextButton
                scope.launch {
                    loading = true
                    failure = null
                    result = null
                    related = null
                    relatedCoverage = null
                    try {
                        val repo = GithubRepo.parse(status.source.repository) ?: error("Invalid repository")
                        val endpoint = GithubUrls.api("repos", repo.owner, repo.name, "compare", "${chosen.tag}...${head.tag}")
                            .newBuilder().addQueryParameter("per_page", "15").build()
                        val payload = api.json(endpoint, null)
                        val rows = payload.arrayObjects("commits").take(15).map { row ->
                            val sha = row.optString("sha").takeIf(String::isNotBlank)
                            val description = row.optJSONObject("commit")?.optString("message").orEmpty()
                                .lineSequence().firstOrNull().orEmpty().take(180)
                            ComparedCommit(sha, listOfNotNull(sha?.take(8), description.takeIf(String::isNotBlank)).joinToString(" · "))
                        }
                        result = Comparison(payload.optInt("total_commits", rows.size).coerceAtLeast(rows.size), rows,
                            GithubUrls.web(payload.optString("html_url")))
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        failure = if (e is GithubFailure) e.message else "Sem conexão para comparar as versões agora."
                    } finally { loading = false }
                }
            }) { Text("Consultar commits") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}
