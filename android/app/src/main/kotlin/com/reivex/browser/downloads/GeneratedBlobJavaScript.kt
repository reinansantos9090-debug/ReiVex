package com.reivex.browser.downloads

/** Fixed source bodies for the dedicated frame-bound isolated-world reply proxy, not evaluateJavascript. */
internal object GeneratedBlobJavaScript {
    const val ASSET = "reivex_generated_blob.js"
    const val WORLD = "ReiVexGeneratedBlob"
    const val SINK = "reiVexGeneratedBlobSink"
    const val READY = "ready"
    const val BINARY_VERSION: Byte = 1
    const val BINARY_HEADER_BYTES = 21

    private const val API = "globalThis.__reiVexGeneratedBlob"

    fun probe(origin: String, page: String): String =
        "$API.probe(${literal(origin)},${literal(page)})"

    fun start(transfer: GeneratedBlobDownloadPolicy.Transfer, origin: String, page: String): String =
        "$API.start(${transfer.link.id},${literal(transfer.link.href)},${literal(transfer.nonce)}," +
            "${literal(origin)},${literal(page)})"

    fun accept(transfer: GeneratedBlobDownloadPolicy.Transfer): String =
        "$API.accept(${literal(transfer.nonce)})"

    fun cancel(transfer: GeneratedBlobDownloadPolicy.Transfer?): String =
        "$API.cancel(${transfer?.nonce?.let(::literal) ?: "null"})"

    private fun literal(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { ch ->
            if (ch in ' '..'~' && ch != '"' && ch != '\\') append(ch)
            else append("\\u").append(ch.code.toString(16).padStart(4, '0'))
        }
        append('"')
    }
}
