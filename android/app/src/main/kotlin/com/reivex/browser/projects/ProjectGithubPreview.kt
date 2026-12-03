package com.reivex.browser.projects

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
            CommitFrequencySection(repo)
        }
    }
}

@Composable
private fun CommitFrequencySection(repo: GithubRepo) {
    val source = remember { ProjectCommitFrequencySource() }
    val scope = rememberCoroutineScope()
    var loading by remember(repo) { mutableStateOf(false) }
    var result by remember(repo) { mutableStateOf<ProjectCommitFrequency?>(null) }
    var expanded by remember(repo) { mutableStateOf(false) }
    var error by remember(repo) { mutableStateOf<String?>(null) }
    fun read(period: ProjectCommitPeriod) {
        if (loading) return
        loading = true
        error = null
        scope.launch {
            try {
                result = source.read(repo, period)
                expanded = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                error = (failed as? GithubFailure)?.message ?: "Não foi possível consultar os commits."
            } finally {
                loading = false
            }
        }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Text("Frequência de commits", style = MaterialTheme.typography.titleSmall)
    Text("Branch padrão do repositório público, por dia em UTC.", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ProjectCommitPeriod.entries.forEach { period ->
            TextButton(onClick = { read(period) }, enabled = !loading) { Text("Consultar ${period.days} dias") }
        }
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    val data = result ?: return
    Text("${data.period.days} dias até ${remember(data.observedAt) {
        DateFormat.getDateTimeInstance().format(Date(data.observedAt))
    }} (último dia ainda em andamento na consulta).", style = MaterialTheme.typography.bodySmall)
    if (data.partial) Text("Amostra parcial: somente a primeira página (até 100 commits). Os valores podem estar incompletos.")
    val total = data.days.sumOf { it.count }
    Text(if (data.partial) "$total commits observados na amostra" else "$total commits no intervalo")
    if (total > 0) {
        val color = MaterialTheme.colorScheme.primary
        val track = MaterialTheme.colorScheme.surfaceVariant
        val max = data.days.maxOf { it.count }
        Canvas(Modifier.fillMaxWidth().height(80.dp).semantics {
            contentDescription = "Gráfico diário de commits. Os valores por dia estão disponíveis em texto."
        }) {
            val step = size.width / data.days.size
            val width = step * 0.72f
            data.days.forEachIndexed { index, day ->
                val left = step * index + (step - width) / 2f
                drawRect(track, Offset(left, size.height - 1.dp.toPx()), Size(width, 1.dp.toPx()))
                if (day.count > 0) {
                    val height = size.height * day.count / max
                    drawRect(color, Offset(left, size.height - height), Size(width, height))
                }
            }
        }
    }
    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Ocultar valores por dia" else "Ver valores por dia") }
    if (expanded) data.days.forEach { day ->
        Text("${day.date}: ${day.count} " + if (data.partial) "observados" else "commits")
    }
}
