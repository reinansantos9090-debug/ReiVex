package com.reivex.browser.downloads

import org.json.JSONObject
import java.net.HttpURLConnection

/** Per-attempt evidence. Kept in memory and persisted only with existing checkpoints. */
internal class DownloadExternalTransferTrace {
    private var stage = "PREPARING"
    private var redirects = 0
    private var transport = ""
    private var request = ""
    private var status: Int? = null
    private var headerMask = 0

    fun opening(whole: Boolean, range: Boolean, okHttp: Boolean, proxied: Boolean) {
        stage = "CONNECTING"
        request = if (whole || !range) "GET" else "GET_RANGE"
        transport = if (proxied) "PROXY" else if (okHttp) "OKHTTP" else "PLATFORM"
    }

    fun redirected() { redirects = (redirects + 1).coerceAtMost(99) }

    fun received(code: Int, connection: HttpURLConnection) {
        stage = "RESPONSE"
        status = code
        headerMask = listOf("Content-Type", "Content-Length", "Content-Range", "Content-Disposition")
            .foldIndexed(0) { index, mask, name ->
                if (connection.getHeaderField(name).isNullOrBlank()) mask else mask or (1 shl index)
            }
    }

    fun bodyRead() { if (stage == "RESPONSE") stage = "BODY_READ" }
    fun bodyWritten() { if (stage == "BODY_READ") stage = "BODY_WRITTEN" }
    fun bodySynced() { if (stage == "BODY_WRITTEN") stage = "BODY_SYNCED" }

    fun save(row: JSONObject) {
        row.put(EXTERNAL_TRANSFER_TRACE, JSONObject()
            .put("stage", stage)
            .put("redirects", redirects)
            .put("transport", transport)
            .put("request", request)
            .put("status", status)
            .put("responseHeaders", headerMask))
    }
}

internal const val EXTERNAL_TRANSFER_TRACE = "externalTransferTrace"
