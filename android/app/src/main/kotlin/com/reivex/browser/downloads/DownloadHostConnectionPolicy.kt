package com.reivex.browser.downloads

import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore

internal const val DOWNLOAD_MAX_CONNECTIONS_PER_HOST = "downloads.connections_per_host"
internal val downloadHostConnectionChoices = listOf(0, 1, 2, 4, 8, 16)

internal fun parseDownloadHostConnectionLimit(raw: String?): Int =
    raw?.toIntOrNull()?.takeIf { it in downloadHostConnectionChoices } ?: 0

internal class DownloadHostWaitStopped : IOException("A transferência não está mais ativa.")

internal class DownloadHttpResponse(
    val connection: java.net.HttpURLConnection,
    private val permit: AutoCloseable?,
    private val request: AutoCloseable?,
) : AutoCloseable {
    fun endBodyMeasurement() { request?.close() }

    override fun close() {
        try { connection.disconnect() } finally {
            try { endBodyMeasurement() } finally { permit?.close() }
        }
    }
}

/** Counts direct response lifetimes, not pooled sockets. Entries disappear when the last user leaves. */
internal class DownloadHostConnections(val limit: Int, domainLimits: Map<String, Int> = emptyMap()) {
    private val domainLimits = domainLimits.toMap()
    init {
        require(limit in downloadHostConnectionChoices)
        require(limit > 0 || this.domainLimits.isNotEmpty())
    }
    private companion object { val unlimited = AutoCloseable { } }

    private class Host(val semaphore: Semaphore, var users: Int = 0)
    private val hosts = mutableMapOf<String, Host>()

    internal val activeHosts: Int get() = synchronized(hosts) { hosts.size }

    /** A declared ceiling, not the number of currently free slots. */
    fun effectiveLimitFor(host: String): Int = limitForCanonicalDomain(canonicalDomain(host))

    private fun canonicalDomain(host: String): String? =
        if (domainLimits.isEmpty()) null else DownloadDomainRatePolicy.canonicalHost(host)

    private fun limitForCanonicalDomain(canonicalDomain: String?): Int =
        if (canonicalDomain == null) limit
        else DownloadDomainConnectionRules.effectiveLimitForCanonicalHost(canonicalDomain, limit, domainLimits)

    suspend fun acquire(host: String, stillActive: () -> Boolean): AutoCloseable {
        val canonicalDomain = canonicalDomain(host)
        val hostLimit = limitForCanonicalDomain(canonicalDomain)
        if (hostLimit == 0) return unlimited
        val key = canonicalDomain ?: host.trimEnd('.').lowercase(Locale.ROOT)
        val entry = synchronized(hosts) {
            hosts.getOrPut(key) { Host(Semaphore(hostLimit)) }.also { it.users++ }
        }
        fun leave() = synchronized(hosts) {
            if (--entry.users == 0) hosts.remove(key)
        }
        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                if (!stillActive()) throw DownloadHostWaitStopped()
                if (entry.semaphore.tryAcquire()) {
                    val closed = AtomicBoolean(false)
                    return AutoCloseable {
                        if (closed.compareAndSet(false, true)) {
                            try { entry.semaphore.release() } finally { leave() }
                        }
                    }
                }
                delay(200)
            }
        } catch (error: Throwable) {
            leave()
            throw error
        }
    }
}
