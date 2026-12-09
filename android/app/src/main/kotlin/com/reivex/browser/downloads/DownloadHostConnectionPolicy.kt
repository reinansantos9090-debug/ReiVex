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
) : AutoCloseable {
    override fun close() {
        try { connection.disconnect() } finally { permit?.close() }
    }
}

internal interface DownloadHostAdmission {
    val limit: Int
    suspend fun acquire(host: String, stillActive: () -> Boolean): AutoCloseable
}

/** Site budget is scoped to the download's original origin and profile, not negotiated redirects. */
internal class DownloadSiteHostAdmission(
    private val global: DownloadHostAdmission?,
    private val site: DownloadHostConnections,
    private val originalHost: String,
) : DownloadHostAdmission {
    override val limit: Int = minOf(global?.limit ?: site.limit, site.limit)
    override suspend fun acquire(host: String, stillActive: () -> Boolean): AutoCloseable {
        val local = site.acquire(originalHost, stillActive)
        val shared = try { global?.acquire(host, stillActive) } catch (error: Throwable) {
            local.close()
            throw error
        }
        return AutoCloseable { try { shared?.close() } finally { local.close() } }
    }
}

/** Counts direct response lifetimes, not pooled sockets. Entries disappear when the last user leaves. */
internal class DownloadHostConnections(override val limit: Int) : DownloadHostAdmission {
    init { require(limit in downloadHostConnectionChoices && limit > 0) }

    private class Host(val semaphore: Semaphore, var users: Int = 0)
    private val hosts = mutableMapOf<String, Host>()

    internal val activeHosts: Int get() = synchronized(hosts) { hosts.size }

    override suspend fun acquire(host: String, stillActive: () -> Boolean): AutoCloseable {
        val key = host.trimEnd('.').lowercase(Locale.ROOT)
        val entry = synchronized(hosts) {
            hosts.getOrPut(key) { Host(Semaphore(limit)) }.also { it.users++ }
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
