package com.reivex.browser.downloads

import android.Manifest
import android.webkit.PermissionRequest

/** New or unknown WebView permission resources are denied, not forwarded to grant(). */
internal data class BrowserMediaPermission(val request: PermissionRequest, val origin: String, val navigation: Long) {
    val resources: Array<String> = request.resources.copyOf()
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
