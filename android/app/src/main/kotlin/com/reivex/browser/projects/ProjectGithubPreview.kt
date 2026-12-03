package com.reivex.browser.projects

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.reivex.browser.github.GithubFailure
import com.reivex.browser.github.GithubRepo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ProjectGithubPreview(repo: GithubRepo) {
    val scope = rememberCoroutineScope()
    val browser = LocalUriHandler.current
    val source = remember { ProjectGithubPreviewSource() }
    var loading by remember(repo) { mutableStateOf(false) }
    var result by remember(repo) { mutableStateOf<ProjectRemotePreview?>(null) }
    var error by remember(repo) { mutableStateOf<String?>(null) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Resumo público do GitHub", style = MaterialTheme.typography.titleSmall)
            Text(repo.fullName, style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = !loading, onClick = {
                if (!loading) {
                    loading = true
                    error = null
                    scope.launch {
                        try { result = source.read(repo) }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            error = (e as? GithubFailure)?.message ?: "Sem conexão para consultar o repositório."
                        } finally { loading = false }
                    }
                }
            }) { Text(if (result == null) "Consultar resumo" else "Atualizar resumo") }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            result?.let { data ->
                val date = remember(data.observedAt) { DateFormat.getDateTimeInstance().format(Date(data.observedAt)) }
                Text("Consultado em $date. Conteúdo da última leitura nesta tela.", style = MaterialTheme.typography.bodySmall)
                if (data.branches.isNotBlank()) Text("Branch padrão: ${data.branches}")
                ProjectGithubFeed.entries.forEach { feed ->
                    Text(feed.label, style = MaterialTheme.typography.labelLarge)
                    val rows = data.feeds[feed].orEmpty()
                    when {
                        feed in data.failed -> Text("Não foi possível carregar esta seção.")
                        rows.isEmpty() -> Text("Nenhum resultado nesta amostra.")
                        else -> rows.forEach { entry ->
                            TextButton(onClick = {
                                runCatching { browser.openUri(entry.url) }.onFailure { error = "Não foi possível abrir o GitHub." }
                            }) { Text(entry.title) }
                        }
                    }
                }
            }
        }
    }
}
