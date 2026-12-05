package com.reivex.browser.downloads

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Minimal normal-profile snapshots. These intentionally contain no headers or profile identifiers. */
internal data class WorkspaceTabSearchInput(val id: String, val title: String, val url: String)
internal data class WorkspaceLinkSearchInput(val title: String, val url: String)
internal data class WorkspaceOfflineSearchInput(val id: String, val title: String, val site: String)

/** Typed actions keep equal URLs in different stores distinct and offline pages local. */
internal sealed interface BrowserWorkspaceSearchTarget {
    val stableKey: String

    data class ExistingTab(val tabId: String) : BrowserWorkspaceSearchTarget {
        override val stableKey: String get() = "tab:$tabId"
    }

    data class Favorite(val url: String) : BrowserWorkspaceSearchTarget {
        override val stableKey: String get() = "favorite:$url"
    }

    data class Recent(val url: String) : BrowserWorkspaceSearchTarget {
        override val stableKey: String get() = "recent:$url"
    }

    data class OfflinePage(val pageId: String) : BrowserWorkspaceSearchTarget {
        override val stableKey: String get() = "offline:$pageId"
    }
}

internal enum class BrowserWorkspaceSearchSource(val label: String) {
    TAB("Guia aberta"),
    FAVORITE("Favorito"),
    RECENT("Recente"),
    OFFLINE("Salvo offline"),
}

internal data class BrowserWorkspaceSearchResult(
    val target: BrowserWorkspaceSearchTarget,
    val source: BrowserWorkspaceSearchSource,
    val title: String,
    /** Safe host/path label only. Query parameters, fragments and userinfo are never displayed or searched. */
    val address: String,
)

internal object BrowserWorkspaceSearch {
    const val MAX_QUERY_CHARACTERS = 120
    const val MAX_RESULTS = 40
    const val MAX_SOURCE_ITEMS = 500
    private const val MAX_TITLE_CHARACTERS = 512
    private const val MAX_ADDRESS_CHARACTERS = 2_048

    fun search(
        query: String,
        tabs: List<WorkspaceTabSearchInput>,
        favorites: List<WorkspaceLinkSearchInput>,
        recents: List<WorkspaceLinkSearchInput>,
        offlinePages: List<WorkspaceOfflineSearchInput>,
        privateMode: Boolean,
    ): List<BrowserWorkspaceSearchResult> {
        if (privateMode) return emptyList()
        val terms = normalize(query.take(MAX_QUERY_CHARACTERS)).split(WHITESPACE).filter(String::isNotBlank)
        if (terms.isEmpty()) return emptyList()

        val bySource = BrowserWorkspaceSearchSource.entries.associateWith {
            ArrayList<BrowserWorkspaceSearchResult>()
        }
        fun add(
            target: BrowserWorkspaceSearchTarget,
            source: BrowserWorkspaceSearchSource,
            title: String,
            rawAddress: String,
        ) {
            val bucket = bySource.getValue(source)
            if (bucket.size >= MAX_RESULTS) return
            val safeTitle = title.take(MAX_TITLE_CHARACTERS).ifBlank { "Página" }
            val address = addressParts(rawAddress).take(MAX_ADDRESS_CHARACTERS)
            val searchable = normalize("$safeTitle $address")
            if (terms.all(searchable::contains)) {
                bucket += BrowserWorkspaceSearchResult(target, source, safeTitle, address)
            }
        }

        tabs.take(MAX_SOURCE_ITEMS).forEach { tab ->
            if (tab.id.isNotBlank()) add(
                BrowserWorkspaceSearchTarget.ExistingTab(tab.id), BrowserWorkspaceSearchSource.TAB,
                tab.title, tab.url,
            )
        }
        favorites.take(MAX_SOURCE_ITEMS).forEach { link ->
            if (link.url.isNotBlank()) add(
                BrowserWorkspaceSearchTarget.Favorite(link.url), BrowserWorkspaceSearchSource.FAVORITE,
                link.title, link.url,
            )
        }
        recents.take(MAX_SOURCE_ITEMS).forEach { link ->
            if (link.url.isNotBlank()) add(
                BrowserWorkspaceSearchTarget.Recent(link.url), BrowserWorkspaceSearchSource.RECENT,
                link.title, link.url,
            )
        }
        offlinePages.take(MAX_SOURCE_ITEMS).forEach { page ->
            if (page.id.isNotBlank()) add(
                BrowserWorkspaceSearchTarget.OfflinePage(page.id), BrowserWorkspaceSearchSource.OFFLINE,
                page.title, page.site,
            )
        }
        val results = ArrayList<BrowserWorkspaceSearchResult>(MAX_RESULTS)
        for (index in 0 until MAX_RESULTS) {
            for (source in BrowserWorkspaceSearchSource.entries) {
                bySource.getValue(source).getOrNull(index)?.let(results::add)
                if (results.size == MAX_RESULTS) return results
            }
        }
        return results
    }

    private fun addressParts(value: String): String {
        if (value.isBlank()) return ""
        val uri = runCatching { URI(value.take(MAX_ADDRESS_CHARACTERS)) }.getOrNull()
        val host = uri?.host?.takeIf(String::isNotBlank)
        val path = uri?.rawPath.orEmpty().take(MAX_ADDRESS_CHARACTERS)
        if (host != null) return "$host ${decodePath(path)}".trim()
        // OfflinePage.site is currently only the saved host; accept that host-shaped value as-is.
        if (!value.any { it == '@' || it == '/' || it == '\\' || it == '?' || it == '#' || it.isISOControl() } &&
            (':' !in value || value.startsWith("[") && value.endsWith("]"))) {
            return value.take(MAX_ADDRESS_CHARACTERS)
        }
        return ""
    }

    private fun decodePath(path: String): String = runCatching {
        URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8.name())
    }.getOrDefault(path)

    private fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .filterNot { Character.getType(it) in MARK_CATEGORIES }
        .lowercase(Locale.ROOT)
        .trim()

    private val WHITESPACE = Regex("\\s+")
    private val MARK_CATEGORIES = setOf(
        Character.NON_SPACING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
    )
}

/**
 * Live, local-only search UI. The caller supplies only one normal profile's small snapshots.
 * Map BrowserTab to (id,title,url), BrowserStartPageStore.favorites()/recents() to link inputs,
 * and BrowserOfflineStore.list() to offline inputs (id,title,site). The current offline store's
 * `site` field is host-only; it does not persist the original offline URL path. The browser's
 * current history source here is the capped recents list, not a complete visit-history index.
 * Route ExistingTab by tab ID, Favorite/Recent through browser URL
 * navigation, and OfflinePage by its ID into the local offline viewer; never navigate its site.
 * Callers must suppress this dialog in private mode and read no request headers or other profiles.
 */
@Composable
internal fun BrowserWorkspaceSearchDialog(
    tabs: List<WorkspaceTabSearchInput>,
    favorites: List<WorkspaceLinkSearchInput>,
    recents: List<WorkspaceLinkSearchInput>,
    offlinePages: List<WorkspaceOfflineSearchInput>,
    offlineLoading: Boolean,
    privateMode: Boolean,
    onSelect: (BrowserWorkspaceSearchTarget) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    // Match bounded snapshots away from the UI, and only display results for the
    // current query while the user is typing.
    val matching by produceState<Pair<String, List<BrowserWorkspaceSearchResult>>?>(
        null, query, tabs, favorites, recents, offlinePages, privateMode,
    ) {
        val submitted = query
        if (submitted.isBlank() || privateMode) {
            value = null
        } else {
            delay(120)
            val found = withContext(Dispatchers.Default) {
                BrowserWorkspaceSearch.search(submitted, tabs, favorites, recents, offlinePages, privateMode)
            }
            value = submitted to found
        }
    }
    val results = matching?.takeIf { it.first == query }?.second
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Buscar neste navegador") },
        text = {
            if (privateMode) {
                Text("A busca local não está disponível na navegação privada.")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it.take(BrowserWorkspaceSearch.MAX_QUERY_CHARACTERS) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Título, domínio ou caminho") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    )
                    if (offlineLoading) Text("Carregando páginas salvas…", style = MaterialTheme.typography.labelMedium)
                    when {
                        query.isBlank() -> Text("Digite para buscar nas guias, favoritos, recentes e páginas salvas offline.")
                        results == null -> Text("Buscando neste perfil…")
                        results.isEmpty() -> Text("Nenhum resultado local.")
                        else -> {
                            Text(
                                if (results.size == BrowserWorkspaceSearch.MAX_RESULTS) "40 resultados (limite da busca)"
                                else "${results.size} resultados",
                                style = MaterialTheme.typography.labelMedium,
                            )
                            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                                itemsIndexed(results, key = { index, item -> "${index}:${item.target.stableKey}" }) { _, result ->
                                    Column(
                                        Modifier.fillMaxWidth().clickable { onSelect(result.target) }
                                            .semantics { role = Role.Button }
                                            .padding(vertical = 8.dp, horizontal = 4.dp),
                                    ) {
                                        Text(result.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text(result.source.label, style = MaterialTheme.typography.labelSmall)
                                            if (result.address.isNotBlank()) Text(
                                                result.address, style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                            )
                                        }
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
