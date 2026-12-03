package com.reivex.browser.github

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

internal class GithubDashboardCountsCardState {
    var snapshot by mutableStateOf<GithubPublicCounts?>(null)
    var fromCache by mutableStateOf(true)
    var ready by mutableStateOf(false)

    val summary: String
        get() = snapshot?.let { "${it.openPullRequests} PRs abertas · ${it.openIssues} issues abertas" }
            ?: if (ready) "Nenhuma consulta salva" else "Lendo consulta salva…"

    val details: String
        get() = snapshot?.let {
            val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(Date(it.checkedAtMillis))
            val label = if (fromCache) "Consulta anterior" else "Consultado em"
            "${it.repository.fullName} · $label $stamp"
        } ?: "Consulte um repositório público. Não usa sua conta GitHub."
}

/** Called from the Dashboard, but only the dialog's explicit button starts a network request. */
@Composable
internal fun rememberGithubDashboardCountsCardState(): GithubDashboardCountsCardState {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { GithubDashboardMetricsStore(context) }
    val state = remember(store) { GithubDashboardCountsCardState() }
    LaunchedEffect(store) {
        state.snapshot = store.read()
        state.ready = true
    }
    return state
}

@Composable
internal fun GithubDashboardCountsDialog(state: GithubDashboardCountsCardState, onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember(context) { GithubDashboardMetricsStore(context) }
    val source = remember { GithubPublicCountsSource() }
    val scope = rememberCoroutineScope()
    var repository by remember { mutableStateOf(state.snapshot?.repository?.fullName.orEmpty()) }
    var pending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val requested = GithubRepo.parse(repository)

    AlertDialog(
        onDismissRequest = { if (!pending) onClose() },
        title = { Text("Contagem pública do GitHub") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.snapshot != null) {
                    Text(state.summary)
                    Text(state.details, style = MaterialTheme.typography.bodySmall)
                }
                Text("Os totais vêm da busca do GitHub, que pode levar um tempo para refletir mudanças.")
                OutlinedTextField(
                    value = repository, onValueChange = { repository = it.take(140); error = null },
                    singleLine = true, enabled = !pending,
                    label = { Text("Repositório (dono/nome)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (pending) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = state.ready && !pending && requested != null,
                onClick = {
                    val target = requested ?: return@TextButton
                    pending = true
                    error = null
                    scope.launch {
                        try {
                            val fresh = source.fetch(target)
                            store.save(fresh)
                            state.snapshot = fresh
                            state.fromCache = false
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            state.fromCache = true
                            error = (e as? GithubFailure)?.message ?: "Não foi possível atualizar a contagem."
                        } finally {
                            pending = false
                        }
                    }
                },
            ) { Text("Atualizar contagem") }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !pending) { Text("Fechar") } },
    )
}
