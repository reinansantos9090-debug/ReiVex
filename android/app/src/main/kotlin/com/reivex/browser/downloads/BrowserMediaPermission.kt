package com.reivex.browser.downloads

import android.Manifest
import android.webkit.PermissionRequest
import android.webkit.WebView

/** New or unknown WebView permission resources are denied, not forwarded to grant(). */
internal class BrowserMediaPermission(
    val request: PermissionRequest, val owner: WebView, val origin: String, val navigation: Long,
) {
    val resources: Array<String> = request.resources.copyOf()
    private val decision = BrowserMediaDecision { if (it) request.grant(resources) else request.deny() }
    fun finish(allowed: Boolean) = decision.finish(allowed)
    fun cancelFromWebView() = decision.cancel()
    val androidPermissions: Array<String>? = resources.takeIf { it.isNotEmpty() }
        ?.map {
            when (it) {
                PermissionRequest.RESOURCE_VIDEO_CAPTURE -> Manifest.permission.CAMERA
                PermissionRequest.RESOURCE_AUDIO_CAPTURE -> Manifest.permission.RECORD_AUDIO
                else -> return@map null
            }
        }?.takeIf { it.none { item -> item == null } }?.filterNotNull()?.distinct()?.toTypedArray()
    val description: String get() = when {
        resources.size > 1 -> "câmera e microfone"
        PermissionRequest.RESOURCE_VIDEO_CAPTURE in resources -> "câmera"
        else -> "microfone"
    }
}


/** A WebView permission can receive at most one answer, on the UI thread. */
internal class BrowserMediaDecision(private val respond: (Boolean) -> Unit) {
    private var finished = false

    fun finish(allowed: Boolean) {
        if (finished) return
        finished = true
        respond(allowed)
    }

    fun cancel() { finished = true }
}
