package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.swig.settings_pack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal fun TorrentOptions.networkSettings(): SettingsPack {
    val settings = SettingsPack().connectionsLimit(globalConnections).activeDownloads(1)
        .downloadRateLimit(maxDownloadKiB * 1024).validateHttpsTrackers(true)
        .listenInterfaces("0.0.0.0:$listenPort,[::]:$listenPort")
    fun flag(key: settings_pack.bool_types, value: Boolean) = settings.setBoolean(key.swigValue(), value)
    fun number(key: settings_pack.int_types, value: Int) = settings.setInteger(key.swigValue(), value)
    settings.setEnableDht(dht)
    settings.setEnableLsd(lsd && !anonymous)
    settings.setWebtorrentStunServer("")
    settings.setMaxMetadataSize(MAX_TORRENT_METADATA_BYTES)
    flag(settings_pack.bool_types.enable_upnp, incoming && upnp && !anonymous)
    flag(settings_pack.bool_types.enable_natpmp, incoming && natPmp && !anonymous)
    flag(settings_pack.bool_types.enable_incoming_tcp, incoming)
    flag(settings_pack.bool_types.enable_incoming_utp, incoming && utp)
    flag(settings_pack.bool_types.enable_outgoing_utp, utp)
    flag(settings_pack.bool_types.anonymous_mode, anonymous)
    flag(settings_pack.bool_types.ssrf_mitigation, true)
    flag(settings_pack.bool_types.listen_system_port_fallback, randomPort)
    flag(settings_pack.bool_types.prefer_rc4, encryption == TorrentEncryption.PREFER)
    number(settings_pack.int_types.connections_slack, 0)
    number(settings_pack.int_types.max_retry_port_bind, portRetries)
    val enc = when (encryption) {
        TorrentEncryption.OFF -> settings_pack.enc_policy.pe_disabled
        TorrentEncryption.REQUIRE -> settings_pack.enc_policy.pe_forced
        else -> settings_pack.enc_policy.pe_enabled
    }
    val off = settings_pack.enc_policy.pe_disabled.swigValue()
    number(settings_pack.int_types.in_enc_policy, if (encryptIncoming) enc.swigValue() else off)
    number(settings_pack.int_types.out_enc_policy, if (encryptOutgoing) enc.swigValue() else off)
    return settings
}

/** One native network budget (connections and ports) across the download and all seed workers. */
internal class TorrentSessionPool {
    private val lock = Mutex()
    private var session: SessionManager? = null
    private var users = 0
    private var applied: TorrentOptions? = null
    private var stoppedSafely = true

    /** Residual disk I/O may survive handle removal while any lease keeps the session alive. */
    fun canReadDetachedStaging(): Boolean {
        if (!lock.tryLock()) return false
        return try { users == 0 && session == null && stoppedSafely } finally { lock.unlock() }
    }

    suspend fun acquire(options: TorrentOptions, start: (SessionManager, SessionParams) -> Unit): SessionManager =
        lock.withLock {
            val previous = session
            val active = if (previous == null) {
                val fresh = SessionManager()
                stoppedSafely = false
                try {
                    start(fresh, SessionParams(options.networkSettings()))
                    fresh.resume()
                } catch (error: Throwable) {
                    stoppedSafely = runCatching { fresh.stop() }.isSuccess
                    throw error
                }
                session = fresh
                applied = options
                fresh
            } else {
                if (applied != options) {
                    previous.applySettings(options.networkSettings())
                    applied = options
                }
                previous
            }
            users++
            active
        }

    suspend fun release(active: SessionManager) = withContext(NonCancellable + Dispatchers.IO) {
        lock.withLock {
            check(session === active && users > 0)
            if (--users == 0) {
                session = null
                applied = null
                active.stop()
                stoppedSafely = true
            }
        }
    }
}
