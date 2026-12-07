package com.reivex.browser.downloads

import com.reivex.browser.ui.components.VexAlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun BrowserWorkspaceResultsDialog(
    session: BrowserWorkspaceSearchSession,
    tabs: List<WorkspaceTabSearchInput>,
    readSources: suspend () -> BrowserWorkspaceSearchSession.Sources?,
    onSelect: suspend (BrowserWorkspaceSearchTarget, WorkspaceTabSearchInput?) -> Boolean,
    onDismiss: () -> Unit,
) {
    var query by remember(session) { mutableStateOf("") }
    var revision by remember(session) { mutableStateOf(0) }
    var sections by remember(session, query, tabs, revision) {
        mutableStateOf<List<BrowserWorkspaceSearchSession.Section>?>(null)
    }
    var readFailed by remember(session, revision) { mutableStateOf(false) }
    var sources by remember(session, revision) { mutableStateOf<BrowserWorkspaceSearchSession.Sources?>(null) }
    val hasQuery = query.isNotBlank()
    var selecting by remember(session) { mutableStateOf(false) }
    var selectionFailed by remember(session, query) { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()

    // Read storage once per review, not on every keystroke. Failed/stale
    // selections can explicitly refresh the sources.
    LaunchedEffect(session, hasQuery, revision) {
        if (!hasQuery || sources != null || readFailed) return@LaunchedEffect
        val loaded = readSources()
        if (loaded == null) readFailed = true else sources = loaded
    }
    LaunchedEffect(session, query, tabs, revision, sources) {
        val snapshot = sources ?: return@LaunchedEffect
        if (query.isBlank()) return@LaunchedEffect
        delay(180)
        sections = withContext(Dispatchers.Default) { session.search(query, tabs, snapshot) }
    }

    VexAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Buscar neste navegador") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it.take(BrowserWorkspaceSearch.MAX_QUERY_CHARACTERS) },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !selecting,
                    label = { Text("Título, domínio ou caminho") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                )
                if (selecting) Text("Verificando resultado…")
                if (selectionFailed) Text("O resultado já não está disponível.")
                val current = sections
                when {
                    query.isBlank() -> Text("Busque nas guias abertas, favoritos, histórico recente e páginas offline.")
                    readFailed -> TextButton(onClick = { revision++ }) { Text("Não foi possível buscar. Tentar de novo") }
                    current == null -> Text("Buscando neste perfil…")
                    current.isEmpty() -> Text("Nenhum resultado neste perfil.")
                    else -> {
                        if (current.sumOf { it.results.size } == BrowserWorkspaceSearch.MAX_RESULTS) {
                            Text("Até 40 resultados. Refine a busca para ver outras páginas.",
                                style = MaterialTheme.typography.labelMedium)
                        }
                        LazyColumn(Modifier.heightIn(max = 360.dp)) {
                            current.forEach { section ->
                                item {
                                    Text(section.source.heading, style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.padding(top = 8.dp).semantics { heading() })
                                }
                                items(section.results) { result ->
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .clickable(enabled = !selecting, role = Role.Button) {
                                                if (!selecting) {
                                                    selecting = true
                                                    selectionFailed = false
                                                    keyboard?.hide()
                                                    val target = result.target
                                                    val shownTab = (target as? BrowserWorkspaceSearchTarget.ExistingTab)
                                                        ?.let { id -> tabs.firstOrNull { it.id == id.tabId } }
                                                    scope.launch {
                                                        try {
                                                            if (!onSelect(target, shownTab)) {
                                                                selectionFailed = true
                                                                revision++
                                                            }
                                                        } finally {
                                                            selecting = false
                                                        }
                                                    }
                                                }
                                            }.padding(horizontal = 4.dp, vertical = 9.dp),
                                    ) {
                                        Text(result.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        if (result.address.isNotBlank()) Text(
                                            result.address, style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
        shape = RoundedCornerShape(24.dp),
    )
}

private val BrowserWorkspaceSearchSource.heading: String
    get() = when (this) {
        BrowserWorkspaceSearchSource.TAB -> "Guias abertas"
        BrowserWorkspaceSearchSource.FAVORITE -> "Favoritos"
        BrowserWorkspaceSearchSource.RECENT -> "Histórico recente"
        BrowserWorkspaceSearchSource.OFFLINE -> "Páginas offline"
    }
