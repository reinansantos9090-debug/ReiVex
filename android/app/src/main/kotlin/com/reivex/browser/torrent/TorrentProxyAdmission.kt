package com.reivex.browser.torrent

import java.io.IOException

internal const val TORRENT_PROXY_BLOCKED =
    "Torrent em espera: conexão por proxy P2P não verificada. Nenhuma conexão direta foi aberta."

internal class TorrentProxyUnavailable : IOException(TORRENT_PROXY_BLOCKED)

/** A direct session and a policy change are mutually exclusive. A native session
 * whose stop failed retains its lease until process death, rather than allowing
 * the UI to claim that direct P2P was stopped. */
internal class TorrentProxyAdmission {
    private var directSessions = 0

    @Synchronized
    fun enter(readRequireProxy: () -> Boolean): AutoCloseable {
        if (readRequireProxy()) throw TorrentProxyUnavailable()
        directSessions++
        var closed = false
        return AutoCloseable {
            synchronized(this) {
                if (!closed) {
                    closed = true
                    directSessions--
                }
            }
        }
    }

    @Synchronized
    fun setRequired(required: Boolean, write: () -> Unit) {
        check(!required || directSessions == 0) {
            "Pause os downloads e a semeadura de torrents e feche a busca de metadados antes de exigir proxy P2P."
        }
        write()
    }
}
