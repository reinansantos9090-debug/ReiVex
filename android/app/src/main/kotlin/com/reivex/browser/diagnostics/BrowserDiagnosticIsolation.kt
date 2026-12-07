package com.reivex.browser.diagnostics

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
    SELECTION_CALLBACK(15, "Sem a ação extra do menu de seleção"),
    NATIVE_AD_BLOCK(16, "Sem o motor nativo do bloqueador"),
    MEDIA_CALLBACKS(17, "Sem os callbacks de mídia");

    val bit: Int get() = if (this == STANDARD) 0 else 1 shl code
}

/** Immutable per-WebView snapshot. Exclusions never modify feature preferences. */
internal class BrowserDiagnosticSelection private constructor(val mask: Int) {
    operator fun contains(component: BrowserDiagnosticIsolation): Boolean = (mask and component.bit) != 0

    fun with(component: BrowserDiagnosticIsolation, isolated: Boolean): BrowserDiagnosticSelection =
        fromMask(if (isolated) mask or component.bit else mask and component.bit.inv())

    val cosmeticScript get() = BrowserDiagnosticIsolation.COSMETIC_BRIDGE !in this &&
        BrowserDiagnosticIsolation.COSMETIC_SCRIPT !in this
    val cosmeticListener get() = BrowserDiagnosticIsolation.COSMETIC_BRIDGE !in this &&
        BrowserDiagnosticIsolation.COSMETIC_LISTENER !in this
    val cosmeticReply get() = BrowserDiagnosticIsolation.COSMETIC_REPLY !in this
    val mediaScript get() = BrowserDiagnosticIsolation.MEDIA_BRIDGE !in this &&
        BrowserDiagnosticIsolation.MEDIA_SCRIPT !in this
    val mediaListener get() = BrowserDiagnosticIsolation.MEDIA_BRIDGE !in this &&
        BrowserDiagnosticIsolation.MEDIA_LISTENER !in this
    val nativeAdBlock get() = BrowserDiagnosticIsolation.NATIVE_AD_BLOCK !in this
    val mediaCallbacks get() = BrowserDiagnosticIsolation.MEDIA_CALLBACKS !in this

    override fun equals(other: Any?): Boolean = other is BrowserDiagnosticSelection && other.mask == mask
    override fun hashCode(): Int = mask

    companion object {
        private val knownMask = BrowserDiagnosticIsolation.entries.fold(0) { mask, item -> mask or item.bit }
        val STANDARD = BrowserDiagnosticSelection(0)
        val ALL = BrowserDiagnosticSelection(knownMask)
        fun fromMask(mask: Int) = BrowserDiagnosticSelection(mask and knownMask)
    }
}
