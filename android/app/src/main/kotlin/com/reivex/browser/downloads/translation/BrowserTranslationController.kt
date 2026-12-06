package com.reivex.browser.downloads.translation

import android.app.PendingIntent
import android.content.Context
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.json.JSONArray
import kotlin.coroutines.resume

internal data class BrowserTranslationUiState(
    val visible: Boolean = false,
    val sourceTag: String = "",
    val targetTag: String = "",
    val sources: List<String> = emptyList(),
    val targets: List<String> = emptyList(),
    val availability: PlatformTranslationAvailability? = null,
    val checking: Boolean = false,
    val translating: Boolean = false,
    val translated: Boolean = false,
    val partial: Boolean = false,
    val confirmSettings: Boolean = false,
    val error: String? = null,
)

internal object BrowserTranslationUiPolicy {
    fun suggestedSource(attributeLanguage: String?, supportedSources: List<String>): String {
        val candidate = PlatformTranslationPolicy.normalizeLanguageTag(attributeLanguage.orEmpty()) ?: return ""
        return supportedSources.firstOrNull {
            PlatformTranslationPolicy.normalizeLanguageTag(it)?.equals(candidate, ignoreCase = true) == true
        }.orEmpty()
    }

    fun suggestedTarget(pairs: List<PlatformLanguagePair>, source: String): String {
        if (source.isBlank()) return ""
        val readyTargets = pairs.filter {
            PlatformTranslationPolicy.normalizeLanguageTag(it.sourceTag)?.equals(source, ignoreCase = true) == true &&
                it.readiness == PlatformPairReadiness.ON_DEVICE
        }.mapNotNull { PlatformTranslationPolicy.normalizeLanguageTag(it.targetTag) }
        return readyTargets.firstOrNull { it.equals("pt-BR", true) }
            ?: readyTargets.firstOrNull().orEmpty()
    }

    fun canTranslate(state: BrowserTranslationUiState): Boolean =
        !state.checking && !state.translating &&
            state.sourceTag.isNotBlank() && state.targetTag.isNotBlank() &&
            !state.sourceTag.equals(state.targetTag, true) &&
            state.availability == PlatformTranslationAvailability.Ready

    fun canApply(
        request: BrowserTranslationRequest,
        currentRequest: BrowserTranslationRequest?,
        privateMode: Boolean,
        pageLoading: Boolean,
        activeWebViewMatches: Boolean,
    ): Boolean = currentRequest == request && !privateMode && !pageLoading && activeWebViewMatches
}

internal class BrowserTranslationController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val adapter: AndroidPageTranslationAdapter,
    private val evaluate: suspend (WebView, String) -> String?,
    private val isCurrent: (BrowserTranslationRequest) -> Boolean,
    private val activeWebView: () -> WebView?,
) {
    var state by mutableStateOf(BrowserTranslationUiState())
        private set

    private var request: BrowserTranslationRequest? = null
    private var token: String? = null
    private var work: Job? = null
    private var generation = 0
    private var supportedPairs = emptyList<PlatformLanguagePair>()

    fun open(pageRequest: BrowserTranslationRequest, pageLanguage: String?) {
        clear()
        request = pageRequest
        token = null
        val initialLanguage = PlatformTranslationPolicy.normalizeLanguageTag(pageLanguage.orEmpty()).orEmpty()
        state = BrowserTranslationUiState(visible = true, sourceTag = initialLanguage, checking = true)
        val operation = ++generation
        work = scope.launch {
            val options = try {
                withTimeout(8_000L) { adapter.supportedLanguageOptions(context) }
            } catch (_: TimeoutCancellationException) {
                PlatformLanguageOptions(PlatformServiceReadiness.QUERY_FAILED)
            }
            if (operation != generation || !isCurrent(pageRequest)) return@launch
            val pairs = options.pairs.filter { it.readiness != PlatformPairReadiness.NOT_AVAILABLE }
            supportedPairs = pairs
            val sources = pairs.mapNotNull { PlatformTranslationPolicy.normalizeLanguageTag(it.sourceTag) }.distinct().sorted()
            val source = BrowserTranslationUiPolicy.suggestedSource(initialLanguage, sources)
            val target = BrowserTranslationUiPolicy.suggestedTarget(pairs, source)
            state = state.copy(
                sourceTag = source,
                targetTag = target,
                sources = sources,
                targets = targetsFor(source),
                checking = false,
                availability = null,
                error = serviceMessage(options.readiness) ?: if (sources.isEmpty())
                    "O Android não informou idiomas compatíveis." else null,
            )
            if (source.isNotEmpty() && target.isNotEmpty()) refreshAvailability(pageRequest, operation)
        }
    }

    fun setSource(tag: String) {
        if (tag !in state.sources || state.translating) return
        val targets = targetsFor(tag)
        val target = state.targetTag.takeIf(targets::contains)
            ?: BrowserTranslationUiPolicy.suggestedTarget(supportedPairs, tag)
        state = state.copy(sourceTag = tag, targetTag = target, targets = targets,
            availability = null, error = null, checking = false)
        retryAvailability()
    }

    fun setTarget(tag: String) {
        if (tag !in state.targets || state.translating) return
        state = state.copy(targetTag = tag, availability = null, error = null)
        retryAvailability()
    }

    private fun targetsFor(source: String): List<String> = supportedPairs.asSequence().filter {
        PlatformTranslationPolicy.normalizeLanguageTag(it.sourceTag).equals(source, ignoreCase = true)
    }.mapNotNull { PlatformTranslationPolicy.normalizeLanguageTag(it.targetTag) }.distinct().sorted().toList()

    fun retryAvailability() {
        val page = request ?: return
        if (!state.visible || state.translating || state.sourceTag.isBlank() || state.targetTag.isBlank() ||
            !isCurrent(page)) return
        refreshAvailability(page, ++generation)
    }

    fun askOpenSettings() {
        if (state.availability is PlatformTranslationAvailability.DownloadRequired) {
            state = state.copy(confirmSettings = true)
        }
    }

    fun dismissSettingsConfirmation() {
        state = state.copy(confirmSettings = false)
    }

    fun confirmOpenSettings() {
        val pending = (state.availability as? PlatformTranslationAvailability.DownloadRequired)?.settingsIntent
        state = state.copy(confirmSettings = false)
        if (pending == null) {
            state = state.copy(error = "As configurações de tradução não estão disponíveis neste dispositivo.")
        } else runCatching { pending.send() }
            .onFailure { state = state.copy(error = "Não foi possível abrir as configurações do Android.") }
    }

    fun translate() {
        val pageRequest = request ?: return
        val source = state.sourceTag
        val target = state.targetTag
        if (source.isBlank() || target.isBlank() || source.equals(target, true)) {
            state = state.copy(error = "Escolha idiomas de origem e destino diferentes.")
            return
        }
        work?.cancel()
        val operation = ++generation
        state = state.copy(translating = true, error = null)
        work = scope.launch {
            try {
                requireCurrent(pageRequest, operation)
                val currentView = activeWebView()?.takeIf { isCurrent(pageRequest) } ?: return@launch
                val pageToken = BrowserTranslationPolicy.newToken()
                token = pageToken
                val script = BrowserTranslationScripts.extract(pageToken) ?: error("Falha ao preparar a página.")
                val raw = evaluate(currentView, script)
                requireCurrent(pageRequest, operation)
                val snapshot = BrowserTranslationPolicy.decodeSnapshot(raw, pageToken)
                    ?: error("Não foi possível extrair texto visível desta página.")
                val results = adapter.translate(
                    context = context,
                    request = pageRequest,
                    snapshot = snapshot,
                    sourceTag = source,
                    targetTag = target,
                    currentRequest = { request?.takeIf { generation == operation } },
                    activeBrowserWebView = { activeWebView() === currentView },
                    privateMode = { activeWebView() == null },
                    pageLoading = { !isCurrent(pageRequest) },
                )
                requireCurrent(pageRequest, operation)
                val apply = BrowserTranslationPolicy.applyScript(pageToken, results)
                    ?: error("Falha ao preparar o resultado.")
                val resultRaw = evaluate(currentView, apply)
                requireCurrent(pageRequest, operation)
                val applied = resultRaw?.let { runCatching { JSONArray("[$it]").optInt(0, 0) }.getOrDefault(0) } ?: 0
                if (applied == 0) error("O conteúdo da página mudou; a tradução foi descartada.")
                state = state.copy(
                    visible = false, translating = false, translated = true,
                    partial = snapshot.bounded || applied < snapshot.nodes.size,
                    availability = PlatformTranslationAvailability.Ready,
                )
            } catch (unsupported: PlatformTranslationUnavailable) {
                if (operation == generation && isCurrent(pageRequest)) {
                    discardDomIfCurrent()
                    state = state.copy(translating = false, availability = unsupported.availability)
                }
            } catch (timeout: TimeoutCancellationException) {
                if (operation == generation && isCurrent(pageRequest)) {
                    discardDomIfCurrent()
                    state = state.copy(translating = false, error = "A tradução demorou mais do que o esperado. Tente novamente.")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (operation == generation && isCurrent(pageRequest)) {
                    discardDomIfCurrent()
                    state = state.copy(translating = false, error = "Não foi possível traduzir o texto desta página.")
                }
            }
        }
    }

    fun restoreOriginal() {
        discardDomIfCurrent()
        clear()
    }

    /** Queues a nonce-bound undo, without making navigation wait on WebView callbacks. */
    fun beforeNavigate() {
        discardDomIfCurrent()
        clear()
    }

    private fun discardDomIfCurrent() {
        val script = token?.let(BrowserTranslationPolicy::undoScript) ?: return
        val page = request ?: return
        if (isCurrent(page)) activeWebView()?.let { view ->
            runCatching { view.evaluateJavascript(script, null) }
        }
        token = null
    }

    fun onExternalContextChanged() = beforeNavigate()

    /** A new document invalidates the token; no old-page text is held by the app. */
    fun onMainFrameNavigation() = clear()

    fun close() = beforeNavigate()

    private fun refreshAvailability(pageRequest: BrowserTranslationRequest, operation: Int) {
        work?.cancel()
        work = scope.launch {
            state = state.copy(checking = true)
            val result = try {
                withTimeout(8_000L) { adapter.availability(context, state.sourceTag, state.targetTag) }
            } catch (timeout: TimeoutCancellationException) {
                PlatformTranslationAvailability.ServiceError(timeout)
            }
            if (operation == generation && isCurrent(pageRequest)) {
                state = state.copy(checking = false, availability = result, error = null)
            }
        }
    }

    private suspend fun requireCurrent(pageRequest: BrowserTranslationRequest, operation: Int) {
        if (operation != generation || !isCurrent(pageRequest) || activeWebView() == null) {
            throw CancellationException("Página ou guia alterada.")
        }
    }

    private fun clear() {
        generation++
        work?.cancel()
        work = null
        request = null
        token = null
        supportedPairs = emptyList()
        state = BrowserTranslationUiState()
    }

    private fun serviceMessage(readiness: PlatformServiceReadiness): String? = when (readiness) {
        PlatformServiceReadiness.AVAILABLE -> null
        PlatformServiceReadiness.API_UNSUPPORTED -> "A tradução do sistema requer Android 12 ou posterior."
        PlatformServiceReadiness.SERVICE_UNAVAILABLE -> "Este dispositivo não oferece serviço de tradução do sistema."
        PlatformServiceReadiness.QUERY_FAILED -> "Não foi possível consultar os idiomas disponíveis."
    }
}

internal suspend fun WebView.evaluateTranslationScript(script: String): String? =
    withTimeout(5_000L) {
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine { continuation ->
                evaluateJavascript(script) { value ->
                    if (continuation.isActive) continuation.resume(value)
                }
            }
        }
    }
