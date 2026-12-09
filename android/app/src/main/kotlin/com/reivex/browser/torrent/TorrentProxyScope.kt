package com.reivex.browser.torrent

import android.content.Context

/** Independent from the HTTP proxy. Never load or export HTTP proxy credentials here. */
internal class TorrentProxyScope(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("reivex.torrent_proxy_scope_v1", Context.MODE_PRIVATE)

    fun required(): Boolean = try {
        prefs.getBoolean("require_proxy", false)
    } catch (_: ClassCastException) {
        true // malformed scope never opts back into direct P2P
    }

    fun save(required: Boolean) = admission.setRequired(required) {
        check(prefs.edit().putBoolean("require_proxy", required).commit())
    }

    fun openDirectSession(): AutoCloseable = admission.enter(::required)

    companion object {
        private val admission = TorrentProxyAdmission()
    }
}
