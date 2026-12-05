package com.reivex.browser.downloads.translation

import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.CancellationSignal
import android.view.translation.TranslationCapability
import android.view.translation.TranslationContext
import android.view.translation.TranslationManager
import android.view.translation.TranslationRequest
import android.view.translation.TranslationRequestValue
import android.view.translation.TranslationResponse
import android.view.translation.TranslationResponseValue
import android.view.translation.TranslationSpec
import android.view.translation.Translator
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.coroutines.resumeWithException

internal enum class PlatformPairReadiness {
    ON_DEVICE,
    AVAILABLE_TO_DOWNLOAD,
    DOWNLOADING,
    NOT_AVAILABLE,
}

internal data class PlatformLanguagePair(
    val sourceTag: String,
    val targetTag: String,
    val readiness: PlatformPairReadiness,
)

internal enum class PlatformServiceReadiness {
    AVAILABLE,
    API_UNSUPPORTED,
    SERVICE_UNAVAILABLE,
    QUERY_FAILED,
}

internal data class PlatformLanguageOptions(
    val readiness: PlatformServiceReadiness,
    val pairs: List<PlatformLanguagePair> = emptyList(),
)

internal sealed class PlatformTranslationAvailability {
    object ApiUnsupported : PlatformTranslationAvailability()
    object ServiceUnavailable : PlatformTranslationAvailability()
    object PairUnavailable : PlatformTranslationAvailability()
    object Downloading : PlatformTranslationAvailability()
    data class DownloadRequired(val settingsIntent: PendingIntent?) :
        PlatformTranslationAvailability()
    object Ready : PlatformTranslationAvailability()
    data class ServiceError(val cause: Throwable) : PlatformTranslationAvailability()
}

internal class PlatformTranslationUnavailable(
    val availability: PlatformTranslationAvailability,
) : IllegalStateException(
    when (availability) {
        PlatformTranslationAvailability.ApiUnsupported ->
            "A tradução do sistema requer Android 12 ou posterior."
        PlatformTranslationAvailability.ServiceUnavailable ->
            "Este dispositivo não oferece um serviço de tradução do sistema."
        PlatformTranslationAvailability.PairUnavailable ->
            "O sistema não oferece este par de idiomas."
        PlatformTranslationAvailability.Downloading ->
            "O sistema ainda está preparando este modelo de tradução."
        is PlatformTranslationAvailability.DownloadRequired ->
            "Baixe o modelo nas configurações de tradução do Android e tente novamente."
        PlatformTranslationAvailability.Ready -> "Tradução indisponível."
        is PlatformTranslationAvailability.ServiceError ->
            "Não foi possível consultar o serviço de tradução do Android."
    },
)

/** Pure language-pair matching so capability decisions can be tested without an OEM service. */
internal object PlatformTranslationPolicy {
    const val MAX_BATCH_SIZE = 20

    fun normalizeLanguageTag(tag: String): String? {
        val locale = Locale.forLanguageTag(tag.trim())
        if (locale.language.isBlank() || locale.language.equals("und", ignoreCase = true)) return null
        return locale.toLanguageTag().takeIf { it.isNotBlank() }
    }

    fun selectPair(
        pairs: Iterable<PlatformLanguagePair>,
        sourceTag: String,
        targetTag: String,
    ): PlatformPairReadiness? {
        val source = normalizeLanguageTag(sourceTag) ?: return null
        val target = normalizeLanguageTag(targetTag) ?: return null
        if (source.equals(target, ignoreCase = true)) return null

        return pairs.firstOrNull {
            normalizeLanguageTag(it.sourceTag)?.equals(source, ignoreCase = true) == true &&
                normalizeLanguageTag(it.targetTag)?.equals(target, ignoreCase = true) == true
        }?.readiness
    }
}

/** Uses only Android's on-device TranslationService API; the app makes no translation network call. */
internal class AndroidPageTranslationAdapter {
    private companion object {
        const val CALLBACK_TIMEOUT_MS = 60_000L
    }

    /** Returns exact OS-supported language pairs for explicit source/target selectors. */
    suspend fun supportedLanguageOptions(context: Context): PlatformLanguageOptions {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return PlatformLanguageOptions(PlatformServiceReadiness.API_UNSUPPORTED)
        }
        return try {
            withContext(Dispatchers.IO) {
                Api31.supportedLanguageOptions(context.applicationContext)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PlatformLanguageOptions(PlatformServiceReadiness.QUERY_FAILED)
        }
    }

    suspend fun availability(
        context: Context,
        sourceTag: String,
        targetTag: String,
    ): PlatformTranslationAvailability {
        val source = PlatformTranslationPolicy.normalizeLanguageTag(sourceTag)
            ?: return PlatformTranslationAvailability.PairUnavailable
        val target = PlatformTranslationPolicy.normalizeLanguageTag(targetTag)
            ?: return PlatformTranslationAvailability.PairUnavailable
        if (source.equals(target, ignoreCase = true)) {
            return PlatformTranslationAvailability.PairUnavailable
        }

        val options = supportedLanguageOptions(context)
        when (options.readiness) {
            PlatformServiceReadiness.API_UNSUPPORTED ->
                return PlatformTranslationAvailability.ApiUnsupported
            PlatformServiceReadiness.SERVICE_UNAVAILABLE ->
                return PlatformTranslationAvailability.ServiceUnavailable
            PlatformServiceReadiness.QUERY_FAILED ->
                return PlatformTranslationAvailability.ServiceError(
                    IllegalStateException("Capability query failed."),
                )
            PlatformServiceReadiness.AVAILABLE -> Unit
        }

        return when (PlatformTranslationPolicy.selectPair(options.pairs, source, target)) {
            PlatformPairReadiness.ON_DEVICE -> PlatformTranslationAvailability.Ready
            PlatformPairReadiness.AVAILABLE_TO_DOWNLOAD ->
                PlatformTranslationAvailability.DownloadRequired(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Api31.translationSettingsIntent(context.applicationContext)
                    } else null,
                )
            PlatformPairReadiness.DOWNLOADING -> PlatformTranslationAvailability.Downloading
            PlatformPairReadiness.NOT_AVAILABLE, null ->
                PlatformTranslationAvailability.PairUnavailable
        }
    }

    /**
     * currentRequest binds tab/profile/URL/page epoch. activeBrowserWebView must check identity
     * (currentBrowserWebView === requested WebView); privateMode and pageLoading are re-read live.
     */
    suspend fun translate(
        context: Context,
        request: BrowserTranslationRequest,
        snapshot: BrowserTranslationSnapshot,
        sourceTag: String,
        targetTag: String,
        currentRequest: () -> BrowserTranslationRequest?,
        activeBrowserWebView: () -> Boolean,
        privateMode: () -> Boolean,
        pageLoading: () -> Boolean,
    ): Map<String, String> {
        require(BrowserTranslationPolicy.isValidToken(snapshot.token))
        require(snapshot.nodes.size in 1..BrowserTranslationPolicy.MAX_NODES)
        require(snapshot.nodes.map { it.id }.distinct().size == snapshot.nodes.size)
        require(snapshot.nodes.all {
            it.id.matches(Regex("n[0-9]{1,3}")) &&
                it.text.isNotBlank() &&
                it.text.length <= BrowserTranslationPolicy.MAX_NODE_CHARS
        })
        require(snapshot.nodes.sumOf { it.text.length } <=
            BrowserTranslationPolicy.MAX_TOTAL_CHARS)

        checkCurrent(
            request, currentRequest, activeBrowserWebView, privateMode, pageLoading,
        )
        when (val state = availability(context, sourceTag, targetTag)) {
            PlatformTranslationAvailability.Ready -> Unit
            else -> throw PlatformTranslationUnavailable(state)
        }
        checkCurrent(
            request, currentRequest, activeBrowserWebView, privateMode, pageLoading,
        )

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            throw PlatformTranslationUnavailable(PlatformTranslationAvailability.ApiUnsupported)
        }
        return withTimeout(CALLBACK_TIMEOUT_MS) { Api31.translate(
            context = context.applicationContext,
            sourceTag = requireNotNull(PlatformTranslationPolicy.normalizeLanguageTag(sourceTag)),
            targetTag = requireNotNull(PlatformTranslationPolicy.normalizeLanguageTag(targetTag)),
            snapshot = snapshot,
            current = {
                checkCurrent(
                    request, currentRequest, activeBrowserWebView, privateMode, pageLoading,
                )
            },
            callbackTimeoutMs = CALLBACK_TIMEOUT_MS,
        ) }
    }

    private fun checkCurrent(
        request: BrowserTranslationRequest,
        currentRequest: () -> BrowserTranslationRequest?,
        activeBrowserWebView: () -> Boolean,
        privateMode: () -> Boolean,
        pageLoading: () -> Boolean,
    ) {
        val current = currentRequest()
        check(current != null && BrowserTranslationPolicy.isCurrent(
            request = request,
            tabId = current.tabId,
            profileId = current.profileId,
            pageUrl = current.pageUrl,
            pageEpoch = current.pageEpoch,
            activeWebView = activeBrowserWebView(),
            privateMode = privateMode(),
            pageLoading = pageLoading(),
        )) { "A guia, o perfil, a navegação ou o estado do navegador mudou." }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31 {
        suspend fun supportedLanguageOptions(context: Context): PlatformLanguageOptions {
            val manager = context.getSystemService(TranslationManager::class.java)
                ?: return PlatformLanguageOptions(PlatformServiceReadiness.SERVICE_UNAVAILABLE)

            val capabilities = manager.getOnDeviceTranslationCapabilities(
                TranslationSpec.DATA_FORMAT_TEXT,
                TranslationSpec.DATA_FORMAT_TEXT,
            )
            val pairs = capabilities.map { capability ->
                PlatformLanguagePair(
                    sourceTag = capability.sourceSpec.locale.toLanguageTag(),
                    targetTag = capability.targetSpec.locale.toLanguageTag(),
                    readiness = when (capability.state) {
                        TranslationCapability.STATE_ON_DEVICE -> PlatformPairReadiness.ON_DEVICE
                        TranslationCapability.STATE_AVAILABLE_TO_DOWNLOAD ->
                            PlatformPairReadiness.AVAILABLE_TO_DOWNLOAD
                        TranslationCapability.STATE_DOWNLOADING ->
                            PlatformPairReadiness.DOWNLOADING
                        else -> PlatformPairReadiness.NOT_AVAILABLE
                    },
                )
            }
            return PlatformLanguageOptions(PlatformServiceReadiness.AVAILABLE, pairs)
        }

        fun translationSettingsIntent(context: Context): PendingIntent? = runCatching {
            context.getSystemService(TranslationManager::class.java)
                ?.onDeviceTranslationSettingsActivityIntent
        }.getOrNull()

        @OptIn(InternalCoroutinesApi::class)
        suspend fun translate(
            context: Context,
            sourceTag: String,
            targetTag: String,
            snapshot: BrowserTranslationSnapshot,
            current: () -> Unit,
            callbackTimeoutMs: Long,
        ): Map<String, String> {
            val manager = context.getSystemService(TranslationManager::class.java)
                ?: throw PlatformTranslationUnavailable(
                    PlatformTranslationAvailability.ServiceUnavailable,
                )
            val sourceSpec = TranslationSpec(
                android.icu.util.ULocale.forLanguageTag(sourceTag),
                TranslationSpec.DATA_FORMAT_TEXT,
            )
            val targetSpec = TranslationSpec(
                android.icu.util.ULocale.forLanguageTag(targetTag),
                TranslationSpec.DATA_FORMAT_TEXT,
            )
            val translationContext = TranslationContext.Builder(sourceSpec, targetSpec).build()

            current()
            val translator = withTimeout(callbackTimeoutMs) {
                awaitTranslator(manager, translationContext, context.mainExecutor)
            }
            try {
                val results = LinkedHashMap<String, String>(snapshot.nodes.size)
                snapshot.nodes.chunked(PlatformTranslationPolicy.MAX_BATCH_SIZE).forEach { batch ->
                    current()
                    currentCoroutineContext().ensureActive()

                    val requestValues = batch.map { TranslationRequestValue.forText(it.text) }
                    val translationRequest = TranslationRequest.Builder()
                        .setFlags(TranslationRequest.FLAG_TRANSLATION_RESULT)
                        .setTranslationRequestValues(requestValues)
                        .build()
                    val response = withTimeout(callbackTimeoutMs) {
                        awaitResponse(
                            translator, translationRequest, context.mainExecutor,
                        )
                    }
                    check(response.isFinalResponse) {
                        "O serviço retornou uma resposta parcial sem conclusão."
                    }
                    check(response.translationStatus ==
                        TranslationResponse.TRANSLATION_STATUS_SUCCESS
                    ) { "O serviço de tradução não concluiu a solicitação." }

                    val values = response.translationResponseValues
                    check(values.size() == batch.size) {
                        "A resposta do serviço não corresponde aos textos enviados."
                    }
                    batch.forEachIndexed { index, node ->
                        val value = values.get(index)
                        check(value != null &&
                            value.statusCode == TranslationResponseValue.STATUS_SUCCESS
                        ) { "Um bloco da página não pôde ser traduzido." }
                        val translated = value.text?.toString().orEmpty()
                        check(translated.isNotBlank() &&
                            translated.length <= BrowserTranslationPolicy.MAX_NODE_CHARS
                        ) { "O serviço retornou um bloco vazio ou acima do limite." }
                        results[node.id] = translated
                    }
                }
                current()
                check(results.size == snapshot.nodes.size)
                return results
            } finally {
                translator.destroy()
            }
        }

        @OptIn(InternalCoroutinesApi::class)
        private suspend fun awaitTranslator(
            manager: TranslationManager,
            translationContext: TranslationContext,
            executor: Executor,
        ): Translator = suspendCancellableCoroutine { continuation ->
            try {
                manager.createOnDeviceTranslator(translationContext, executor) { translator ->
                    if (translator == null) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(
                                IllegalStateException(
                                    "O serviço não criou um tradutor no dispositivo.",
                                ),
                            )
                        }
                    } else {
                        val token = continuation.tryResume(translator, null) { _, dropped, _ ->
                            runCatching { dropped.destroy() }
                        }
                        if (token == null) translator.destroy()
                        else continuation.completeResume(token)
                    }
                }
            } catch (failure: Exception) {
                if (continuation.isActive) continuation.resumeWithException(failure)
            }
        }

        @OptIn(InternalCoroutinesApi::class)
        private suspend fun awaitResponse(
            translator: Translator,
            request: TranslationRequest,
            executor: Executor,
        ): TranslationResponse = suspendCancellableCoroutine { continuation ->
            val cancellation = CancellationSignal()
            continuation.invokeOnCancellation { cancellation.cancel() }
            try {
                translator.translate(request, cancellation, executor) { response ->
                    if (!response.isFinalResponse) return@translate
                    val token = continuation.tryResume(response)
                    if (token != null) continuation.completeResume(token)
                }
            } catch (failure: Exception) {
                if (continuation.isActive) continuation.resumeWithException(failure)
            }
        }
    }
}
