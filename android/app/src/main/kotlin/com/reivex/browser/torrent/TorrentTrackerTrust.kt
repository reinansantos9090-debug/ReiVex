package com.reivex.browser.torrent

import android.content.Context
import android.system.Os
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64

/** jlibtorrent's bundled OpenSSL does not use Android's Java trust manager. */
internal object TorrentTrackerTrust {
    fun start(context: Context, session: SessionManager, params: SessionParams) {
        // This common start path serves downloads, seeds and magnet metadata previews.
        // A broken configured list must not silently turn into an unfiltered session.
        params.installTorrentPeerBlocklist(TorrentIpBlocklistStore(context).read())
        val bundle = runCatching { writeSystemBundle(context) }.getOrNull()
        if (bundle == null) {
            // Still works for peers/DHT/HTTP; never turn certificate checks off.
            session.start(params)
            return
        }
        synchronized(this) {
            val previous = Os.getenv("SSL_CERT_FILE")
            try {
                Os.setenv("SSL_CERT_FILE", bundle.absolutePath, true)
                session.start(params)
                // Synchronously query the native session thread so its SSL
                // context has finished loading the temporary CA bundle.
                session.isPaused
            } finally {
                if (previous == null) Os.unsetenv("SSL_CERT_FILE")
                else Os.setenv("SSL_CERT_FILE", previous, true)
                bundle.delete()
            }
        }
    }

    private fun writeSystemBundle(context: Context): File {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val pem = Base64.getMimeEncoder(64, byteArrayOf(10))
        val bundle = File.createTempFile("torrent-system-roots-", ".pem", context.cacheDir)
        try {
            bundle.bufferedWriter(Charsets.US_ASCII).use { writer ->
                val names = store.aliases()
                var count = 0
                while (names.hasMoreElements()) {
                    val name = names.nextElement()
                    if (!name.startsWith("system:")) continue
                    val cert = store.getCertificate(name) as? X509Certificate ?: continue
                    writer.appendLine("-----BEGIN CERTIFICATE-----")
                    writer.appendLine(pem.encodeToString(cert.encoded))
                    writer.appendLine("-----END CERTIFICATE-----")
                    count++
                }
                check(count > 0)
            }
            return bundle
        } catch (e: Exception) {
            bundle.delete()
            throw e
        }
    }
}
