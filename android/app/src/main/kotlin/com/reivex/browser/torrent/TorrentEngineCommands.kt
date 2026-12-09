package com.reivex.browser.torrent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.yield

internal enum class TorrentEngineCommand { RECHECK, ANNOUNCE }

internal enum class TorrentEngineResult(val message: String) {
    REQUESTED("Comando recebido pelo motor de torrents."),
    UNAVAILABLE("O torrent não tem uma sessão ativa compatível com esse comando."),
    NO_TRACKER("Este torrent não tem rastreador para anunciar."),
    TOO_SOON("Aguarde antes de pedir outro anúncio."),
    FAILED("O motor não conseguiu executar o comando."),
}

internal fun TorrentJob.acceptsEngineCommand(command: TorrentEngineCommand): Boolean =
    when (command) {
        TorrentEngineCommand.RECHECK -> phase == TorrentPhase.DOWNLOADING && !seedPending && !seedingNow
        TorrentEngineCommand.ANNOUNCE -> phase == TorrentPhase.DOWNLOADING || (seedPending && seedingNow)
    }

internal fun canRequestBatchSeed(job: TorrentJob, options: TorrentOptions): Boolean =
    job.phase == TorrentPhase.READY && !job.seedPending && !job.seedingNow &&
        job.downloaded == job.total && options.allowsSeeding(job.seedBytes, job.seedMillis / 1000, job.total)

/** Single pending request tied to a worker lease, never carried over to a future native handle. */
internal class TorrentEngineCommandInbox {
    class Lease(val id: String)
    class Request(val command: TorrentEngineCommand) {
        val result = CompletableDeferred<TorrentEngineResult>()
    }
    private data class Target(val lease: Lease, var request: Request? = null, var taken: Boolean = false)
    private val targets = HashMap<String, Target>()
    private val lock = Any()

    fun open(id: String): Lease = synchronized(lock) {
        Lease(id).also { lease ->
            targets.put(id, Target(lease))?.request?.result?.complete(TorrentEngineResult.UNAVAILABLE)
        }
    }

    fun close(lease: Lease) = synchronized(lock) {
        val target = targets[lease.id]
        if (target?.lease === lease) {
            targets.remove(lease.id)
            target.request?.result?.complete(TorrentEngineResult.UNAVAILABLE)
        }
        Unit
    }

    fun submit(id: String, command: TorrentEngineCommand): Request? = synchronized(lock) {
        val target = targets[id] ?: return@synchronized null
        if (target.request != null) return@synchronized null
        Request(command).also { target.request = it; target.taken = false }
    }

    fun take(lease: Lease): Request? = synchronized(lock) {
        val target = targets[lease.id]?.takeIf { it.lease === lease && !it.taken } ?: return@synchronized null
        val request = target.request ?: return@synchronized null
        target.taken = true
        request.takeUnless { it.result.isCancelled } ?: run {
            target.request = null
            null
        }
    }

    fun finish(lease: Lease, request: Request, result: TorrentEngineResult) = synchronized(lock) {
        val target = targets[lease.id]?.takeIf { it.lease === lease && it.request === request }
        if (target != null) {
            target.request = null
            request.result.complete(result)
        }
        Unit
    }
}

internal data class TorrentBatchSeedResult(val queued: Int, val unavailable: Int, val notChecked: Int = 0)
internal data class TorrentBatchSeedProgress(val total: Int, val checked: Int, val queued: Int)

private const val TORRENT_BATCH_SEED_GROUP_SIZE = 16

/** No per-action cap: walk the frozen selection in bounded slices without starting work in parallel. */
internal suspend fun processTorrentSeedBatch(
    ids: Set<String>,
    stopRequested: () -> Boolean = { false },
    onProgress: (TorrentBatchSeedProgress) -> Unit = {},
    admit: suspend (String) -> Boolean,
): TorrentBatchSeedResult {
    var checked = 0
    var queued = 0
    onProgress(TorrentBatchSeedProgress(ids.size, checked, queued))
    for (group in ids.asSequence().chunked(TORRENT_BATCH_SEED_GROUP_SIZE)) {
        for (id in group) {
            currentCoroutineContext().ensureActive()
            if (stopRequested()) return TorrentBatchSeedResult(queued, checked - queued, ids.size - checked)
            if (admit(id)) queued++
            checked++
            onProgress(TorrentBatchSeedProgress(ids.size, checked, queued))
        }
        yield()
    }
    return TorrentBatchSeedResult(queued, checked - queued)
}
