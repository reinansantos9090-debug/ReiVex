package com.reivex.browser.torrentsearch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexSectionLabel
import com.reivex.browser.ui.components.VexEmptyState

/**
 * Manual, one-shot search against a Torznab endpoint the user entered. Neither endpoint nor API key is
 * persisted. A result is only handed to the caller for review; this screen never enqueues a torrent.
 */
@Composable
fun TorrentSearchScreen(
    onBack: () -> Unit,
    onReviewMagnet: (String) -> Unit,
) {
    var endpoint by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<TorznabResult>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val searcher = remember { TorznabSearch() }

    Column(Modifier.fillMaxSize().imePadding()) {
        VexScreenHeader("Pesquisar torrents", "Busca pontual em um provedor configurado por você", onBack = onBack)
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "search-form") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    VexSectionLabel("Provedor de pesquisa")
                    Text(
                        "Use seu próprio provedor Torznab (por exemplo, Jackett ou Prowlarr). O ReiVex não inclui indexadores padrão.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it.take(2_048) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Endereço da API Torznab") },
                        placeholder = { Text("https://servidor/.../api") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it.take(512) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Chave de API (opcional)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
                    )
                    VexSectionLabel("Consultar torrents")
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it.take(TorznabSearch.MAX_QUERY_CHARS) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("O que deseja pesquisar?") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            if (!loading) runSearch(scope, searcher, endpoint, query, apiKey,
                                { loading = it }, { results = it }, { error = it }, { searched = true })
                        }),
                    )
                    Text(
                        "A pesquisa só é enviada quando você toca em Pesquisar. Endereços e chave ficam apenas nesta tela; use HTTPS para proteger a chave.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = { runSearch(scope, searcher, endpoint, query, apiKey,
                            { loading = it }, { results = it }, { error = it }, { searched = true }) },
                        enabled = !loading && endpoint.isNotBlank() && query.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (loading) CircularProgressIndicator(modifier = Modifier.height(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Filled.Search, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(if (loading) "Pesquisando…" else "Pesquisar")
                    }
                    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            if (searched && !loading && error == null && results.isEmpty()) item(key = "empty") {
                VexEmptyState("Nenhum torrent encontrado", "O provedor não retornou um link magnet válido para esta consulta.")
            }
            if (results.isNotEmpty()) {
                item(key = "results-heading") {
                    VexSectionLabel("Resultados", "${results.size} links magnet validados para revisão")
                }
                items(results, key = { it.magnetUri }) { result ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(result.title, style = MaterialTheme.typography.titleMedium)
                        Text("Link magnet validado", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(enabled = !loading, onClick = { onReviewMagnet(result.magnetUri) }) { Text("Revisar link") }
                    }
                }
            }
        }
    }
}

private fun runSearch(
    scope: kotlinx.coroutines.CoroutineScope,
    searcher: TorznabSearch,
    endpoint: String,
    query: String,
    apiKey: String,
    loading: (Boolean) -> Unit,
    results: (List<TorznabResult>) -> Unit,
    error: (String?) -> Unit,
    searched: () -> Unit,
) {
    loading(true)
    error(null)
    scope.launch {
        try {
            val found = withContext(Dispatchers.IO) { searcher.search(endpoint, query, apiKey) }
            results(found)
            searched()
        } catch (failure: Exception) {
            results(emptyList())
            // Network/parser exception messages may contain the full request URL, including its API key.
            error((failure as? IllegalArgumentException)?.message?.take(240) ?: "Não foi possível pesquisar neste provedor. Confira a conexão e a resposta da API.")
            searched()
        } finally {
            loading(false)
        }
    }
}
