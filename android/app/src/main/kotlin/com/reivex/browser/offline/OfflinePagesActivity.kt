package com.reivex.browser.offline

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
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.reivex.browser.ui.components.VexScreenHeader
import com.reivex.browser.ui.components.VexEmptyState
import com.reivex.browser.ui.theme.ReiVexComposeTheme
import java.io.ByteArrayInputStream
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class OfflinePagesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val workspace = intent.getStringExtra(WORKSPACE)?.takeIf { it.length in 1..128 } ?: run { finish(); return }
        setContent {
            ReiVexComposeTheme {
                Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    OfflinePages(browserOfflineStore(this, workspace), workspace, onBack = ::finish)
                }
            }
        }
    }

    internal companion object {
        private const val WORKSPACE = "offline.workspace"
        fun intent(context: Context, workspace: String) =
            Intent(context, OfflinePagesActivity::class.java).putExtra(WORKSPACE, workspace)
    }
}

@Composable
private fun OfflinePages(store: BrowserOfflineStore, workspace: String, onBack: () -> Unit) {
    var updates by remember(workspace) { mutableIntStateOf(0) }
    var remove by remember(workspace) { mutableStateOf<OfflinePage?>(null) }
    var confirmed by remember(workspace) { mutableStateOf<OfflinePage?>(null) }
    var preview by remember(workspace) { mutableStateOf<OfflinePage?>(null) }
    var message by remember(workspace) { mutableStateOf<String?>(null) }
    var query by remember(workspace) { mutableStateOf("") }
    val pages by produceState<List<OfflinePage>?>(null, workspace, updates) {
        val result = withContext(Dispatchers.IO) { runCatching { store.list() } }
        value = result.getOrDefault(emptyList())
        if (result.isFailure) message = "Não foi possível ler a biblioteca offline."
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
    } ?: LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 20.dp)) {
        item { VexScreenHeader("Biblioteca offline", "Páginas guardadas neste perfil", onBack = onBack) }
        item {
            Text(
                "Páginas guardadas para ler sem internet. Vídeos e recursos não baixados podem ficar indisponíveis.",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            message?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error) }
        }
        when (val current = pages) {
            null -> item { CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp)) }
            else -> {
                if (current.isNotEmpty()) item(key = "search") {
                    OutlinedTextField(value = query, onValueChange = { query = it.take(120) },
                        label = { Text("Procurar páginas salvas") }, singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            focusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            cursorColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp))
                }
                val visible = current.filter { it.title.contains(query.trim(), ignoreCase = true) ||
                    it.site.contains(query.trim(), ignoreCase = true) }
                if (current.isNotEmpty() && visible.isEmpty()) item {
                    VexEmptyState("Nenhum resultado", "Tente outro título ou endereço.", Modifier.padding(horizontal = 16.dp))
                }
                if (current.isEmpty()) item {
                    VexEmptyState(
                        "Sua biblioteca está vazia",
                        "Abra uma página no navegador e escolha Salvar para ler offline.",
                        Modifier.padding(horizontal = 16.dp),
                    )
                }
                items(visible, key = { it.id }) { page ->
                    var actionsOpen by remember(page.id) { mutableStateOf(false) }
                    val day = java.text.DateFormat.getDateInstance().format(Date(page.savedAt))
                    ListItem(
                        headlineContent = { Text(page.title, maxLines = 2) },
                        supportingContent = {
                            Column {
                                Text(listOf(page.site, day).filter(String::isNotBlank).joinToString(" · "))
                                Text("Toque para ler sem internet", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        trailingContent = {
                            Box {
                                IconButton(onClick = { actionsOpen = true }) {
                                    Icon(Icons.Filled.MoreVert, "Opções de ${page.title}")
                                }
                                DropdownMenu(expanded = actionsOpen, onDismissRequest = { actionsOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Ler sem internet") },
                                        onClick = { actionsOpen = false; preview = page },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Excluir") },
                                        leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                                        onClick = { actionsOpen = false; remove = page },
                                    )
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
    remove?.let { page ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Excluir página salva?") },
            text = { Text("A cópia offline de ${page.title} será apagada deste perfil.") },
            confirmButton = { TextButton(onClick = { remove = null; confirmed = page }) { Text("Excluir") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Cancelar") } })
    }
}

@Composable
private fun OfflinePreview(page: OfflinePage, store: BrowserOfflineStore, onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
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
        VexScreenHeader(page.title, "Cópia local", onBack = onBack)
        val grant = uri
        when {
            failed -> Text("Não foi possível abrir a cópia neste WebView.", Modifier.padding(16.dp))
            grant == null -> CircularProgressIndicator(Modifier.padding(16.dp).size(24.dp))
            else -> {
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
                                failed = true
                                return true
                            }
                        }
                        loadUrl(grant.toString())
                    }
                }, modifier = Modifier.weight(1f).fillMaxWidth(), onRelease = {
                    it.stopLoading()
                    it.destroy()
                })
            }
        }
    }
}
