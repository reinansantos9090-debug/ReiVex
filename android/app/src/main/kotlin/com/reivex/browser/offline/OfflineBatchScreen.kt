package com.reivex.browser.offline

import com.reivex.browser.downloads.BrowserAuxiliaryDialog
import android.net.http.SslError
import android.view.View
import android.webkit.ClientCertRequest
import android.webkit.HttpAuthHandler
import android.webkit.SslErrorHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.reivex.browser.downloads.BrowserAdBlock
import com.reivex.browser.ui.components.VexScreenHeader
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

internal class OfflineBatchRun(val plan: OfflineBatchPolicy.Plan) {
    var cancelled by mutableStateOf(false)
        private set
    var interruptCurrent: (() -> Unit)? = null

    fun cancel() {
        if (cancelled) return
        cancelled = true
        interruptCurrent?.invoke()
    }
}

private enum class OfflineBatchResult { SAVED, SKIPPED, FAILED, LIMIT }

@Composable
internal fun OfflineBatchReview(
    entries: List<OfflineBatchPolicy.Entry>,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit,
) {
    var selected by remember { mutableStateOf(emptySet<String>()) }
    BrowserAuxiliaryDialog(
        onDismissRequest = onDismiss,
        title = { Text("Salvar guias offline") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Escolha até ${OfflineBatchPolicy.MAX_SELECTION} guias. As páginas serão abertas na tela, uma por vez, e podem usar os cookies do perfil atual.")
                Text("A cópia pode não incluir conteúdo que depende de JavaScript.")
                if (entries.isEmpty()) Text("Nenhuma guia aberta pode ser incluída.")
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(entries, key = { it.tabId }) { entry ->
                        val checked = entry.tabId in selected
                        val enabled = checked || selected.size < OfflineBatchPolicy.MAX_SELECTION
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(value = checked, enabled = enabled, role = Role.Checkbox) { choose ->
                                    selected = if (choose) selected + entry.tabId else selected - entry.tabId
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked, onCheckedChange = null, enabled = enabled)
                            Column(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp)) {
                                Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(entry.url, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selected) }, enabled = selected.isNotEmpty()) {
                Text("Abrir e salvar (${selected.size})")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
internal fun OfflineBatchScreen(
    run: OfflineBatchRun,
    isSessionCurrent: () -> Boolean,
    isTabCurrent: (OfflineBatchPolicy.Entry) -> Boolean,
    bindProfile: (WebView) -> Boolean,
    onFinished: (String) -> Unit,
) {
    val results = remember(run) { mutableStateListOf<OfflineBatchResult>() }
    val entries = run.plan.entries
    val entry = entries.getOrNull(results.size).takeUnless { run.cancelled && run.interruptCurrent == null }
    BackHandler { run.cancel() }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            VexScreenHeader(
                title = if (run.cancelled) "Encerrando…" else "Salvando guias offline",
                subtitle = "Processadas: ${results.size} de ${entries.size}",
            ) {
                TextButton(onClick = run::cancel, enabled = !run.cancelled) { Text("Cancelar") }
            }
            if (entries.isNotEmpty()) {
                LinearProgressIndicator(
                    progress = { results.size.toFloat() / entries.size },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
            }
            if (entry == null) {
                LaunchedEffect(run) {
                    val saved = results.count { it == OfflineBatchResult.SAVED }
                    val failed = results.count { it == OfflineBatchResult.FAILED }
                    val limited = results.count { it == OfflineBatchResult.LIMIT }
                    val skipped = entries.size - saved - failed - limited
                    val prefix = if (run.cancelled) "Salvamento interrompido. " else ""
                    onFinished("${prefix}Salvas: $saved · Ignoradas: $skipped · Falhas: $failed · Limite offline: $limited.")
                }
            } else {
                Text(entry.url, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                key(entry.tabId) {
                    OfflineBatchCapture(
                        run, entry, isSessionCurrent, { isTabCurrent(entry) }, bindProfile,
                        onResult = { results.add(it) },
                    )
                }
            }
        }
    }
}

private const val PAGE_TIMEOUT_MS = 25_000L
private const val ARCHIVE_TIMEOUT_MS = 20_000L

@Composable
private fun OfflineBatchCapture(
    run: OfflineBatchRun,
    entry: OfflineBatchPolicy.Entry,
    isSessionCurrent: () -> Boolean,
    isTabCurrent: () -> Boolean,
    bindProfile: (WebView) -> Boolean,
    onResult: (OfflineBatchResult) -> Unit,
) {
    var browser by remember { mutableStateOf<WebView?>(null) }
    var setupFailed by remember { mutableStateOf(false) }
    val document = remember { OfflineBatchDocument(entry.url) }
    var failed by remember { mutableStateOf(false) }
    var rendererGone by remember { mutableStateOf(false) }

    fun unexpectedNavigation() {
        document.invalidate()
        run.cancel()
    }

    AndroidView<View>(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            val view = try { WebView(context) } catch (_: RuntimeException) { null }
            if (view == null || !bindProfile(view)) {
                view?.destroy()
                setupFailed = true
                View(context)
            } else {
                view.apply {
                    settings.javaScriptEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.setSupportMultipleWindows(false)
                    settings.mediaPlaybackRequiresUserGesture = true
                    setDownloadListener { _, _, _, _, _ -> document.invalidate(); failed = true }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (request.isForMainFrame && browser === view) unexpectedNavigation()
                            return true
                        }

                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            val blocked = if (request.isForMainFrame) {
                                if (request.method != "GET" || request.url.toString() != entry.url ||
                                    request.requestHeaders.keys.any { it.equals("Authorization", true) ||
                                        it.equals("Proxy-Authorization", true) }
                                ) {
                                    view.post { if (browser === view) unexpectedNavigation() }
                                    true
                                } else false
                            } else BrowserAdBlock.blocked(request, entry.url)
                            return if (blocked) WebResourceResponse("text/plain", "UTF-8",
                                ByteArrayInputStream(byteArrayOf())) else null
                        }

                        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                            if (browser === view && !document.start(url)) unexpectedNavigation()
                        }

                        override fun onPageCommitVisible(view: WebView, url: String) {
                            if (browser !== view || failed) return
                            if (url != entry.url) unexpectedNavigation()
                            else if (view.url == url) document.commit(url)
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            if (browser !== view || failed) return
                            if (url != entry.url) unexpectedNavigation()
                            else if (view.url == url) document.finish(url)
                        }

                        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                            if (browser === view && (url != entry.url || isReload)) unexpectedNavigation()
                        }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            if (browser === view && request.isForMainFrame) { document.invalidate(); failed = true }
                        }

                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                            if (browser === view && request.isForMainFrame) { document.invalidate(); failed = true }
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            if (browser === view) {
                                rendererGone = true
                                document.invalidate()
                                failed = true
                            }
                            return true
                        }

                        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                            handler.cancel()
                            if (browser === view) { document.invalidate(); failed = true }
                        }

                        override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
                            handler.cancel()
                            if (browser === view) { document.invalidate(); failed = true }
                        }

                        override fun onReceivedClientCertRequest(view: WebView, request: ClientCertRequest) {
                            request.cancel()
                            if (browser === view) { document.invalidate(); failed = true }
                        }
                    }
                }
                browser = view
                view
            }
        },
        onReset = null,
        onRelease = { view ->
            if (view is WebView) {
                browser = null
                document.invalidate()
                if (!rendererGone) view.stopLoading()
                (view.parent as? android.view.ViewGroup)?.removeView(view)
                view.destroy()
            }
        },
    )

    LaunchedEffect(browser, setupFailed) {
        if (setupFailed) {
            onResult(OfflineBatchResult.FAILED)
            return@LaunchedEffect
        }
        val view = browser ?: return@LaunchedEffect
        val job = coroutineContext[Job]
        var archiveAccepted = false
        var result = OfflineBatchResult.SKIPPED
        // Once the guarded archive callback succeeds, let the single store commit return its
        // actual result. Cancelling during that write must not hide an already saved page.
        val interrupt: () -> Unit = {
            document.invalidate()
            if (!rendererGone) view.stopLoading()
            if (!archiveAccepted) job?.cancel()
        }
        run.interruptCurrent = interrupt
        fun contextCurrent(): Boolean = !run.cancelled && isSessionCurrent() && browser === view
        fun viewVisible(): Boolean = !rendererGone && view.isAttachedToWindow && view.isShown &&
            view.windowVisibility == View.VISIBLE && view.width > 0 && view.height > 0

        try {
            if (!contextCurrent()) { run.cancel(); return@LaunchedEffect }
            if (!isTabCurrent()) return@LaunchedEffect
            val epoch = withTimeoutOrNull(PAGE_TIMEOUT_MS) {
                while (!viewVisible() && contextCurrent()) delay(40)
                if (!contextCurrent() || !isTabCurrent()) return@withTimeoutOrNull null
                view.loadUrl(entry.url)
                var readyEpoch = document.captureEpoch(view.url)
                while (readyEpoch == null && contextCurrent() && !failed && isTabCurrent() && viewVisible()) {
                    delay(40)
                    readyEpoch = document.captureEpoch(view.url)
                }
                readyEpoch
            }
            if (!contextCurrent()) { run.cancel(); return@LaunchedEffect }
            if (!isTabCurrent()) { run.cancel(); return@LaunchedEffect }
            if (failed || epoch == null) {
                result = OfflineBatchResult.FAILED
                return@LaunchedEffect
            }
            saveBrowserOfflinePage(
                view, run.plan.profile, allowRefreshSource = true,
                archiveTimeoutMillis = ARCHIVE_TIMEOUT_MS,
                onArchiveAccepted = { archiveAccepted = true },
            ) {
                val current = contextCurrent() && isTabCurrent()
                if (!current || (!failed && (!viewVisible() || document.captureEpoch(view.url) != epoch))) {
                    run.cancel()
                    false
                } else !failed
            }
            result = OfflineBatchResult.SAVED
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: OfflineLimitException) {
            result = OfflineBatchResult.LIMIT
        } catch (_: Exception) {
            if (!run.cancelled) result = OfflineBatchResult.FAILED
        } finally {
            if (run.interruptCurrent === interrupt) run.interruptCurrent = null
            if (run.cancelled || job?.isActive == true) onResult(result)
        }
    }
}
