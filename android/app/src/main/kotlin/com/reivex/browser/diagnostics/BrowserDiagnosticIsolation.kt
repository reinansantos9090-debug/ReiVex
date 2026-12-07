package com.reivex.browser.diagnostics

import java.util.concurrent.atomic.AtomicReference

/** One controlled change (or the paired bridge components) per browser Activity. Codes are exported. */
internal enum class BrowserDiagnosticIsolation(val code: Int, val label: String) {
    STANDARD(0, "Normal (comparação)"),
    COSMETIC_BRIDGE(1, "Sem a ponte dos filtros visuais"),
    COSMETIC_REPLY(2, "Sem a resposta dos filtros visuais"),
    COSMETIC_SCRIPT(3, "Sem o script dos filtros visuais"),
    COSMETIC_LISTENER(4, "Sem o receptor dos filtros visuais"),
    MEDIA_BRIDGE(5, "Sem a ponte da captura de mídia"),
    MEDIA_SCRIPT(6, "Sem o script da captura de mídia"),
    MEDIA_LISTENER(7, "Sem o receptor da captura de mídia"),
    VAULT_BRIDGE(8, "Sem a ponte do cofre de senhas"),
    BLOB_BRIDGE(9, "Sem a ponte dos arquivos gerados pelo site"),
    SERVICE_WORKER_OBSERVER(10, "Sem a observação de Service Workers"),
    MEDIA_NETWORK_OBSERVER(11, "Sem a observação de mídia nas requisições"),
    POPUP_VIEW(12, "Sem a abertura de janelas auxiliares"),
    ANDROID_AUTOFILL(13, "Sem preenchimento automático do Android"),
    WEBVIEW_RESTORE(14, "Sem restaurar o estado interno do WebView"),
    SELECTION_CALLBACK(15, "Sem a ação extra do menu de seleção");

    val cosmeticScript get() = this != COSMETIC_BRIDGE && this != COSMETIC_SCRIPT
    val cosmeticListener get() = this != COSMETIC_BRIDGE && this != COSMETIC_LISTENER
    val cosmeticReply get() = this != COSMETIC_REPLY
    val mediaScript get() = this != MEDIA_BRIDGE && this != MEDIA_SCRIPT
    val mediaListener get() = this != MEDIA_BRIDGE && this != MEDIA_LISTENER
}

/** Process-local: a restart always returns to standard, and no Intent can arm a trial. */
internal class BrowserDiagnosticTrial {
    private val next = AtomicReference(BrowserDiagnosticIsolation.STANDARD)

    fun pending(): BrowserDiagnosticIsolation = next.get()

    fun arm(mode: BrowserDiagnosticIsolation) { next.set(mode) }

    fun claim(recording: Boolean): BrowserDiagnosticIsolation {
        val selected = next.getAndSet(BrowserDiagnosticIsolation.STANDARD)
        return if (recording) selected else BrowserDiagnosticIsolation.STANDARD
    }
}
