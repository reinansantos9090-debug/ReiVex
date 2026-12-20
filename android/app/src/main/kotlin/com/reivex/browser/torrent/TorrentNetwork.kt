package com.reivex.browser.torrent

import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.SessionParams
import com.frostwire.jlibtorrent.SettingsPack
import com.frostwire.jlibtorrent.swig.address
import com.frostwire.jlibtorrent.swig.error_code
import com.frostwire.jlibtorrent.swig.ip_filter
import com.frostwire.jlibtorrent.swig.settings_pack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/** Install before the session starts, so no handle can connect with a partially loaded filter. */
internal fun SessionParams.installTorrentPeerBlocklist(rules: List<TorrentIpBlocklist.Rule>) {
    if (rules.isEmpty()) return
    check(rules.size <= TorrentIpBlocklist.MAX_RULES)
    val filter = ip_filter()
    try {
        val status = error_code()
        try {
            val blocked = ip_filter.access_flags.blocked.swigValue().toLong()
            for (rule in rules) {
                status.clear()
                val first = address.from_string(rule.first.numeric(), status)
                try {
                    if (status.failed() || first.is_v4() != (rule.first.width == 32)) throw IOException(FILTER_FAILED)
                    status.clear()
                    val last = address.from_string(rule.last.numeric(), status)
                    try {
                        if (status.failed() || last.is_v4() != first.is_v4()) throw IOException(FILTER_FAILED)
                        filter.add_rule(first, last, blocked)
                    } finally { last.delete() }
                } finally { first.delete() }
            }
        } finally { status.delete() }
        // Preserve tracker routing; the app offers a peer IP list, not a tracker/DHT firewall.
        getSettings().setBoolean(settings_pack.bool_types.apply_ip_filter_to_trackers.swigValue(), false)
        swig().setIp_filter(filter)
    } catch (_: RuntimeException) {
        throw IOException(FILTER_FAILED)
    } catch (_: LinkageError) {
        throw IOException(FILTER_FAILED)
    } finally { filter.delete() }
}

private const val FILTER_FAILED = "Não foi possível aplicar a lista de bloqueio de IP. A sessão não foi iniciada."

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

/**
 * A stalled tracker must not block discovery through another explicit magnet tracker.
 * Never add a tracker or broaden anonymous-mode routing. This affects only the
 * isolated metadata preview, not torrents loaded from a private descriptor.
 */
internal fun configureMagnetPreviewTrackerRace(
    settings: SettingsPack,
    magnet: TorrentMagnetInput,
    options: TorrentOptions,
) {
    if (options.anonymous || magnet.trackers.size < 2) return
    settings.setBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true)
    settings.setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true)
}

/**
 * One native network budget (connections and ports) across the download and all seed workers.
 *
 * Native start/stop run OUTSIDE [lock]: they can block for a while closing
 * peers/DHT/disk, and holding the mutex through them serialized every other
 * acquire/release and staging read behind the slowest stop. Instead the lock
 * only publishes a starting/stopping state with a [CompletableDeferred];
 * concurrent acquirers suspend on that deferred (without holding the lock)
 * and then re-evaluate. The invariants are unchanged: at most one session,
 * a new session only starts after the previous one stopped safely, the
 * network permit is held from before start until after a safe stop, and
 * detached staging is readable only when no session exists and the last
 * stop was safe.
 */
internal class TorrentSessionPool(private val acquireNetworkPermit: () -> AutoCloseable? = { null }) {
    private val lock = Mutex()
    private var session: SessionManager? = null
    private var users = 0
    private var applied: TorrentOptions? = null
    private var stoppedSafely = true
    private var networkPermit: AutoCloseable? = null
    private var starting: CompletableDeferred<SessionManager>? = null
    private var stopping: CompletableDeferred<Boolean>? = null

    /** Residual disk I/O may survive handle removal while any lease keeps the session alive. */
    fun canReadDetachedStaging(): Boolean {
        if (!lock.tryLock()) return false
        return try {
            users == 0 && session == null && starting == null && stopping == null && stoppedSafely
        } finally { lock.unlock() }
    }

    suspend fun acquire(options: TorrentOptions, start: (SessionManager, SessionParams) -> Unit): SessionManager {
        while (true) {
            var waitForStop: CompletableDeferred<Boolean>? = null
            var waitForStart: CompletableDeferred<SessionManager>? = null
            var create: CompletableDeferred<SessionManager>? = null
            lock.withLock {
                val previous = session
                when {
                    previous != null -> {
                        if (applied != options) {
                            previous.applySettings(options.networkSettings())
                            applied = options
                        }
                        users++
                        return previous
                    }
                    stopping != null -> waitForStop = stopping
                    starting != null -> waitForStart = starting
                    else -> {
                        if (!stoppedSafely) throw IOException(
                            "A sessão anterior de torrent não foi encerrada com segurança.")
                        create = CompletableDeferred<SessionManager>().also { starting = it }
                    }
                }
            }
            when {
                waitForStop != null -> waitForStop?.await()
                waitForStart != null -> runCatching { waitForStart?.await() }
                create != null -> return createSession(options, start, checkNotNull(create))
            }
            // A stop/start finished (or a start failed and another waiter may
            // retry creation); loop and re-evaluate under the lock.
        }
    }

    private suspend fun createSession(
        options: TorrentOptions,
        start: (SessionManager, SessionParams) -> Unit,
        created: CompletableDeferred<SessionManager>,
    ): SessionManager = withContext(NonCancellable + Dispatchers.IO) {
        // Once creation is reserved it must publish or clean up even if the
        // caller is cancelled, or a running native session would leak.
        var permit: AutoCloseable? = null
        try {
            permit = acquireNetworkPermit()
            val fresh = SessionManager()
            try {
                // The app's start callback snapshots the private IP list here. Reusing a session
                // deliberately keeps its existing filter; saving a list never drops live peers.
                start(fresh, SessionParams(options.networkSettings()))
                fresh.resume()
            } catch (error: Throwable) {
                val stopped = runCatching { fresh.stop() }.isSuccess
                lock.withLock {
                    stoppedSafely = stopped
                    if (stopped) {
                        permit?.close()
                    } else {
                        networkPermit = permit
                    }
                    if (starting === created) starting = null
                }
                throw error
            }
            lock.withLock {
                session = fresh
                applied = options
                stoppedSafely = false
                networkPermit = permit
                users = 1
                if (starting === created) starting = null
            }
            created.complete(fresh)
            return@withContext fresh
        } catch (error: Throwable) {
            // SessionManager construction itself failed before any native
            // session existed; the previous safe-stop state still holds.
            lock.withLock {
                if (starting === created) {
                    starting = null
                    permit?.close()
                }
            }
            created.completeExceptionally(error)
            throw error
        }
    }

    suspend fun release(active: SessionManager) = withContext(NonCancellable + Dispatchers.IO) {
        var stopSignal: CompletableDeferred<Boolean>? = null
        var permitToClose: AutoCloseable? = null
        lock.withLock {
            check(session === active && users > 0)
            if (--users == 0) {
                session = null
                applied = null
                permitToClose = networkPermit
                networkPermit = null
                stopSignal = CompletableDeferred<Boolean>().also { stopping = it }
            }
        }
        val signal = stopSignal ?: return@withContext
        val stopResult = runCatching { active.stop() }
        val stopped = stopResult.isSuccess
        lock.withLock {
            stoppedSafely = stopped
            if (stopping === signal) stopping = null
            if (stopped) {
                permitToClose?.close()
            } else {
                // Keep holding the network budget, as before: the native
                // session may not have released its ports/peers.
                networkPermit = permitToClose
            }
        }
        signal.complete(stopped)
        stopResult.exceptionOrNull()?.let { throw it }
    }
}
