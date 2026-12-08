package com.reivex.browser.diagnostics

import java.util.concurrent.atomic.AtomicInteger

/** Ephemeral numeric labels only. Frame 0 = child, 1 = main, -1 = unknown. */
internal class BrowserWebTrace {
    val view = nextView.incrementAndGet()
    private var document = 0
    private var nextRequest = 0

    data class Stamp(val view: Int, val document: Int, val request: Int, val frame: Int) {
        fun record(event: DiagnosticEvent, detail: Int = 0) {
            ReiVexDiagnostics.critical(event, detail, view, document, request, frame)
        }
    }

    fun stamp(mainFrame: Boolean): Stamp = Stamp(view, document, ++nextRequest, if (mainFrame) 1 else 0)
    fun record(event: DiagnosticEvent, detail: Int = 0) = ReiVexDiagnostics.critical(event, detail, view, document)
    fun newDocument() {
        ++document
        record(DiagnosticEvent.WEBVIEW_DOCUMENT)
    }

    companion object {
        private val nextView = AtomicInteger()
    }
}
