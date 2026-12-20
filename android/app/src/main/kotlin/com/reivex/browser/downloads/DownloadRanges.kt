package com.reivex.browser.downloads

import com.reivex.browser.proxy.DownloadTransferProxy

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import org.json.JSONObject

/** Shares the existing 250 ms pause-state polling cadence across active HTTP parts. */
internal class DownloadStatePoller(
    private val checkState: () -> Boolean,
    private val elapsedMillis: () -> Long,
    private val intervalMillis: Long = 250L,
) {
    init { require(intervalMillis > 0) }

    @Volatile private var lastCheckAt = Long.MIN_VALUE
    @Volatile private var lastValue = true

    fun isDownloading(): Boolean {
        val now = elapsedMillis()
        if (needsRefresh(now, lastCheckAt)) synchronized(this) {
            val checkedAt = elapsedMillis()
            if (needsRefresh(checkedAt, lastCheckAt)) {
                lastValue = checkState()
                lastCheckAt = checkedAt
            }
        }
        return lastValue
    }

    private fun needsRefresh(now: Long, checkedAt: Long): Boolean =
        checkedAt == Long.MIN_VALUE || (now >= checkedAt && now - checkedAt >= intervalMillis)
}

/** Small parallel waves, committed in order: the player's available prefix is always contiguous. */
internal object DownloadRanges {
    // Preserve sparse bytes only for failures that did not disprove the negotiated
    // entity. The next attempt must still check resource, validator and part hashes.
    fun canRetrySparse(
        error: IOException, checkpoint: JSONObject, attemptStart: Long, configuredRetryLimit: Int,
    ): Boolean {
        if (!SparseHttpCheckpoint.canKeep(checkpoint)) return false
        if (error is DownloadRetryableHttpFailure || error is SocketTimeoutException) return true
        if (error !is IncompleteBody) return false
        val priorFailures = checkpoint.optInt("attempts").coerceAtLeast(0)
        // Leave room for one single-connection attempt under a finite retry budget.
        if (configuredRetryLimit > 0 && priorFailures >= configuredRetryLimit - 1) return false
        // Repeated short 206 responses should not pin a fixed range forever. Use the
        // durable retry count, but allow retries that actually advanced the verified prefix.
        return priorFailures < 2 || checkpoint.optLong("bytes") > attemptStart
    }

    suspend fun receive(
        context: android.content.Context,
        store: DownloadStore,
        id: String,
        url: String,
        headers: Map<String, String>,
        target: DownloadTransferFile,
        start: Long,
        total: Long,
        validator: String,
        connections: Int,
        limiter: DownloadChunkPacer,
        expectedResource: String? = null,
        partPreference: String = "1",
        minimumPartBytes: Long = 0,
        turboMetered: Boolean? = null,
        nextWorkerCap: (() -> Int?)? = null,
        preallocate: Boolean = false,
        rolling: Boolean = false,
        intelligent: Boolean = false,
        balanceTail: Boolean = false,
        useOkHttp: Boolean = false,
        transferProxy: DownloadTransferProxy? = null,
        redirectCookieProvider: DownloadCookieProvider? = null,
        browserProfileBound: Boolean = false,
        progressiveSession: ProgressiveDownloadSession? = null,
        progressiveBlockBytes: Long = 4L * 1024L * 1024L,
        allowMediaHttpDowngrade: Boolean = false,
        followRedirects: Boolean = true,
        savedSparse: org.json.JSONObject? = null,
        space: DownloadSpaceGuard? = null,
        inspectionGeneration: Long? = null,
        pacerForHosts: ((Iterable<String>) -> DownloadChunkPacer)? = null,
        hostConnections: DownloadHostAdmission? = null, originUserAgent: String? = null,
        onBodyBytesRead: ((Int) -> Unit)? = null,
        beforeBodyRead: ((immediately: Boolean) -> Unit)? = null,
    ): Boolean {
        val budgetLease = DownloadTransferMemoryBudget.enter()
        try {
            return receiveWithinBudget(context, store, id, url, headers, target, start, total,
                validator, connections, limiter, expectedResource, partPreference,
                minimumPartBytes, turboMetered, nextWorkerCap, preallocate, rolling,
                intelligent, balanceTail, useOkHttp, transferProxy, redirectCookieProvider,
                browserProfileBound, progressiveSession, progressiveBlockBytes,
                allowMediaHttpDowngrade, followRedirects, savedSparse, space,
                inspectionGeneration, pacerForHosts, hostConnections, originUserAgent,
                onBodyBytesRead, beforeBodyRead)
        } finally {
            budgetLease.close()
        }
    }

    private suspend fun receiveWithinBudget(
        context: android.content.Context,
        store: DownloadStore,
        id: String,
        url: String,
        headers: Map<String, String>,
        target: DownloadTransferFile,
        start: Long,
        total: Long,
        validator: String,
        connections: Int,
        limiter: DownloadChunkPacer,
        expectedResource: String?,
        partPreference: String,
        minimumPartBytes: Long,
        turboMetered: Boolean?,
        nextWorkerCap: (() -> Int?)?,
        preallocate: Boolean,
        rolling: Boolean,
        intelligent: Boolean,
        balanceTail: Boolean,
        useOkHttp: Boolean,
        transferProxy: DownloadTransferProxy?,
        redirectCookieProvider: DownloadCookieProvider?,
        browserProfileBound: Boolean,
        progressiveSession: ProgressiveDownloadSession?,
        progressiveBlockBytes: Long,
        allowMediaHttpDowngrade: Boolean,
        followRedirects: Boolean,
        savedSparse: org.json.JSONObject?,
        space: DownloadSpaceGuard?,
        inspectionGeneration: Long?,
        pacerForHosts: ((Iterable<String>) -> DownloadChunkPacer)?,
        hostConnections: DownloadHostAdmission?,
        originUserAgent: String?,
        onBodyBytesRead: ((Int) -> Unit)?,
        beforeBodyRead: ((immediately: Boolean) -> Unit)?,
    ): Boolean = target.open().use { out ->
        beforeBodyRead?.invoke(true)
        val fingerprint = expectedResource?.takeIf { progressiveSession != null &&
            inspectionGeneration != null && SparseHttpCheckpoint.eligibleTag(validator) }
            ?.let { DownloadStore.digest(ResolvedDownloadResource.key(url, it).toByteArray()) }
        val restored = if (fingerprint != null && savedSparse != null && inspectionGeneration != null) {
            // A SAF/MediaStore write descriptor can expose a write-only
            // FileChannel. Verify from an independently opened reader.
            target.openReader().use { input ->
                SparseHttpCheckpoint.restore(savedSparse, total, inspectionGeneration, fingerprint, validator,
                    start, input.length(), input::readAt)
            }
        } else emptyList()
        val ledger = fingerprint?.let {
            SparseHttpCheckpoint(total, checkNotNull(inspectionGeneration), it, validator, restored)
        }
        val safeLength = restored.lastOrNull()?.range?.endExclusive ?: start
        out.setLength(safeLength)
        if (restored.isNotEmpty() && progressiveSession != null) {
            progressiveSession.replaceVerifiedRanges(buildList {
                if (start > 0) add(ProgressiveByteRange(0, start))
                restored.forEach { add(it.range) }
            }, total)
        }
        if (preallocate) try {
            out.setLength(total)
        } catch (error: DownloadStorageFailure) {
            if (isConfirmedStorageCapacityFailure(error)) throw error
            // Some seekable providers can write but do not support preallocation.
        }
        out.seek(start)
        if (savedSparse != null) store.mutate(id) {
            if (ledger == null) it.remove(SPARSE_HTTP_CHECKPOINT)
            else if (it.optLong("generation", 0) == ledger.generation &&
                it.optString("rangeFallbackResource") == ledger.resourceFingerprint
            ) ledger.store(it)
        }
        // Durable progress (row write + fsync) is coalesced to
        // DOWNLOAD_PROGRESS_PERSIST_MILLIS; live progress is published in
        // memory on every commit. A checkpoint is only persisted after a
        // sync covering it, so a crash can lose at most one interval of
        // progress and resume trims the file back to the persisted prefix.
        var lastPersistedAt = 0L
        var lastSyncAt = 0L
        var persistedPosition = start
        var pendingPosition = start
        var pendingSpeed = 0L
        fun persistProgress(position: Long, speed: Long, force: Boolean) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (!force && position < total &&
                now - lastPersistedAt < DOWNLOAD_PROGRESS_PERSIST_MILLIS) return
            out.sync(metadata = false)
            lastSyncAt = now
            store.mutate(id) {
                // Coalesced flush can land after pause + link renewal; never
                // write this attempt's progress into a renewed/queued row.
                if (it.optString("state") in setOf("DOWNLOADING", "PAUSED") &&
                    (inspectionGeneration == null ||
                        it.optLong("generation", 0) == inspectionGeneration)
                ) {
                    it.put("bytes", position).put("speed", speed)
                    progressiveSession?.let { session -> it.putProgressiveCheckpoint(session) }
                    if (ledger != null && it.optLong("generation", 0) == ledger.generation &&
                        it.optString("rangeFallbackResource") == ledger.resourceFingerprint
                    ) ledger.store(it)
                }
            }
            persistedPosition = position
            lastPersistedAt = now
        }
        val statePoller = DownloadStatePoller(
            checkState = { store.get(id)?.state == "DOWNLOADING" },
            elapsedMillis = android.os.SystemClock::elapsedRealtime,
        )
        val transfer = Transfer(
            url, headers, start, total, validator, limiter, expectedResource,
            redirectCookieProvider = effectiveDownloadCookieProvider(redirectCookieProvider, browserProfileBound),
            useOkHttp = useOkHttp,
            transferProxy = transferProxy,
            browserProfileBound = browserProfileBound,
            allowMediaHttpDowngrade = allowMediaHttpDowngrade,
            followRedirects = followRedirects,
            pacerForHosts = pacerForHosts,
            hostConnections = hostConnections, originUserAgent = originUserAgent,
            onBodyBytesRead = onBodyBytesRead,
            beforeBodyRead = beforeBodyRead,
            beginInspection = inspectionGeneration?.let { generation ->
                { start: Long, end: Long -> DownloadRangeInspection.begin(id, generation, start, end) }
            },
            isDownloading = statePoller::isDownloading,
            isDownloadingStrict = { store.get(id)?.state == "DOWNLOADING" },
            write = {
                space?.beforeWrite(it.size)
                out.write(it)
            },
            sync = {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastSyncAt >= DOWNLOAD_PROGRESS_PERSIST_MILLIS) {
                    out.sync(metadata = false)
                    lastSyncAt = now
                }
            },
            publish = { position, bytes, time ->
                val speed = bytes * 1000 / (android.os.SystemClock.elapsedRealtime() - time).coerceAtLeast(1)
                pendingPosition = position
                pendingSpeed = speed
                DownloadLiveProgress.publish(id, position, speed)
                persistProgress(position, speed, force = false)
                if (progressiveSession == null)
                    DownloadCaptureGuard.probe(context, store, id, target.readUri(), position)
            },
            writeAt = { offset, bytes ->
                space?.beforeWrite(bytes.size)
                out.seek(offset)
                out.write(bytes)
            },
            onSparseCommit = ledger?.let { current -> { part, before, after ->
                current.record(part.offset, part.bytes, before, after)
            } },
            afterProgressivePrefix = { prefix ->
                if (prefix > 0L) DownloadCaptureGuard.probe(context, store, id, target.readUri(), prefix)
            },
        )
        try {
        if (progressiveSession != null) {
            // Each active request holds one whole block; cap the block so
            // connections x block stays inside this transfer's budget share.
            val blockCap = (DownloadTransferMemoryBudget.perTransferBytes() /
                connections.coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS)).coerceAtLeast(256L * 1024)
            return@use receivePrioritized(transfer, progressiveSession,
                android.os.SystemClock::elapsedRealtime, connections,
                minOf(progressiveBlockBytes, blockCap))
        }
        val workers = downloadHttpPartWorkerCeiling(connections, minimumPartBytes, limiter.rateLimited,
            DownloadTransferMemoryBudget.perTransferBytes())
        val turbo = turboMetered?.takeUnless { limiter.rateLimited }?.let { DownloadTurboTuning(workers, partPreference, it) }
        fun currentWorkers() = if (!rolling)
            downloadHttpPartWorkerCeiling(nextWorkerCap?.invoke() ?: workers, minimumPartBytes,
                limiter.rateLimited, DownloadTransferMemoryBudget.perTransferBytes())
            else workers
        val wave: (Long) -> List<LongRange> = { position ->
            val manual = if (!rolling) nextWorkerCap?.invoke() else null
            val selected = turbo?.current?.takeIf { manual == null && !limiter.rateLimited }
                ?: HttpRangeTuning(currentWorkers(), partPreference)
            downloadSegmentWave(position, total, minOf(selected.workers, currentWorkers()), selected.preferredPart, limiter.rateLimited,
                balanceTail = balanceTail, minimumPartBytes = minimumPartBytes,
                maxWaveBytes = DownloadTransferMemoryBudget.perTransferBytes())
        }
        if (intelligent) {
            val maximum = DownloadTransferMemoryBudget.perTransferBytes()
            val minimum = minimumPartBytes.coerceIn(512L * 1024, if (limiter.rateLimited) 1024L * 1024 else maximum)
            receiveSmart(transfer, android.os.SystemClock::elapsedRealtime, workers, minimum,
                DownloadTransferMemoryBudget::perTransferBytes, ::currentWorkers, wave)
        } else if (rolling) receiveRolling(transfer, android.os.SystemClock::elapsedRealtime, workers, wave)
        else receive(transfer, android.os.SystemClock::elapsedRealtime, wave) { bytes, millis, remaining ->
            if (!limiter.rateLimited && nextWorkerCap?.invoke() == null) turbo?.record(bytes, millis, remaining)
        }
        } finally {
            // Flush the coalesced checkpoint on completion, failure,
            // cancellation and pause, so resume keeps every committed byte
            // exactly as the pre-coalescing per-commit checkpoint did. The
            // flush syncs before writing the row, so the persisted prefix
            // is always backed by durable file data.
            val finalState = store.get(id)?.state
            if (pendingPosition > persistedPosition &&
                (finalState == "DOWNLOADING" || finalState == "PAUSED")) {
                runCatching {
                    persistProgress(
                        pendingPosition,
                        if (finalState == "DOWNLOADING") pendingSpeed else 0L,
                        force = true,
                    )
                }
            }
        }
    }

    internal suspend fun receive(
        transfer: Transfer, elapsedMillis: () -> Long, wave: (Long) -> List<LongRange>,
    ): Boolean = receive(transfer, elapsedMillis, wave) { _, _, _ -> }

    internal suspend fun receive(
        transfer: Transfer,
        elapsedMillis: () -> Long,
        wave: (Long) -> List<LongRange>,
        sample: ((bytes: Long, elapsedMillis: Long, remaining: Long) -> Unit),
    ): Boolean = supervisorScope {
        while (transfer.position < transfer.total) {
            ensureActive()
            if (!transfer.isDownloadingNow()) return@supervisorScope false
            val time = elapsedMillis()
            val before = transfer.position
            val parts = wave(before).map { range ->
                async(Dispatchers.IO) { transfer.read(range) }
            }
            try {
                if (!commitAvailablePrefix(transfer, parts.iterator(), time)) return@supervisorScope false
                sample(transfer.position - before, elapsedMillis() - time, transfer.total - transfer.position)
            } finally {
                parts.forEach { it.cancel() }
            }
        }
        true
    }

    /**
     * Buffer only an ordered 16 MiB reservation window. A slot freed by an early
     * out-of-order completion can take more work while the prefix reader is slow.
     * Redistribute only unclaimed bytes; never race a second request for an active range.
     */
    internal suspend fun receiveSmart(
        transfer: Transfer, elapsedMillis: () -> Long, workers: Int, minimum: Long, memoryBudget: Long,
        currentCap: () -> Int = { workers }, wave: (Long) -> List<LongRange>,
    ): Boolean = receiveSmart(transfer, elapsedMillis, workers, minimum, { memoryBudget }, currentCap, wave)

    internal suspend fun receiveSmart(
        transfer: Transfer, elapsedMillis: () -> Long, workers: Int, minimum: Long,
        memoryBudget: () -> Long,
        currentCap: () -> Int = { workers }, wave: (Long) -> List<LongRange>,
    ): Boolean = supervisorScope {
        val active = linkedMapOf<Long, Pair<Long, Deferred<Result<Part>>>>()
        val ready = sortedMapOf<Long, Result<Part>>()
        var next = transfer.position
        var splitFuture = false
        var failed = false
        var committedAt = elapsedMillis()
        try {
            while (transfer.position < transfer.total) {
                ensureActive()
                if (!transfer.isDownloadingNow()) return@supervisorScope false
                val prefix = ArrayList<Part>()
                var prefixEnd = transfer.position
                var prefixFailure: Throwable? = null
                while (true) {
                    val entry = ready.remove(prefixEnd) ?: break
                    val part = entry.getOrNull()
                    if (part == null) {
                        prefixFailure = checkNotNull(entry.exceptionOrNull())
                        break
                    }
                    prefix += part
                    prefixEnd += part.bytes.size
                }
                if (prefix.isNotEmpty()) {
                    if (!transfer.commit(prefix, committedAt)) return@supervisorScope false
                    committedAt = elapsedMillis()
                    prefix.clear()
                }
                prefixFailure?.let { throw it }
                while (!failed && active.size < currentCap().coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS) && next < transfer.total) {
                    val budget = memoryBudget() - (next - transfer.position)
                    if (budget <= 0 || (budget < minimum && transfer.total - next > budget)) break
                    val first = wave(next).first()
                    val baseline = first.last - first.first + 1
                    val adjusted = if (splitFuture) maxOf(minimum, baseline / 2) else baseline
                    val length = minOf(budget, baseline, adjusted)
                    if (length <= 0) break
                    val start = next
                    next += length
                    val span = start until next
                    active[start] = elapsedMillis() to async(Dispatchers.IO) {
                        try { Result.success(transfer.read(span)) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (error: IOException) { Result.failure(error) }
                    }
                }
                if (transfer.position >= transfer.total) break
                check(active.isNotEmpty()) { "Nenhuma faixa em andamento para o próximo trecho." }
                val finished = select<Pair<Long, Result<Part>>> {
                    active.forEach { (start, entry) ->
                        entry.second.onAwait { result -> start to result }
                    }
                }
                val timing = checkNotNull(active.remove(finished.first)).first
                val now = elapsedMillis()
                val headStarted = active[transfer.position]?.first
                splitFuture = finished.first != transfer.position && headStarted != null &&
                    now - headStarted >= maxOf(750L, 2L * (now - timing).coerceAtLeast(0L))
                ready[finished.first] = finished.second
                failed = failed || finished.second.isFailure
            }
            true
        } finally { active.values.forEach { it.second.cancel() } }
    }

    /** Starts a queued range as soon as a committed slot is free, without exceeding the wave budget. */
    internal suspend fun receiveRolling(
        transfer: Transfer, elapsedMillis: () -> Long, connections: Int, wave: (Long) -> List<LongRange>,
    ): Boolean = supervisorScope {
        val pending = ArrayDeque<Deferred<Part>>()
        val max = connections.coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS)
        var next = transfer.position
        fun fill(): Boolean {
            if (!transfer.isDownloadingNow()) return false
            while (next < transfer.total && pending.size < max) {
                val range = wave(next).first()
                next = range.last + 1
                pending.addLast(async(Dispatchers.IO) { transfer.read(range) })
            }
            return true
        }
        try {
            if (!fill()) return@supervisorScope false
            while (pending.isNotEmpty()) {
                ensureActive()
                if (!transfer.isDownloading()) return@supervisorScope false
                val began = elapsedMillis()
                val first = pending.removeFirst()
                val completedPrefix = sequence {
                    yield(first)
                    while (pending.firstOrNull()?.isCompleted == true) yield(pending.removeFirst())
                }
                if (!commitAvailablePrefix(transfer, completedPrefix.iterator(), began)) return@supervisorScope false
                if (transfer.position < transfer.total && !fill()) return@supervisorScope false
            }
            transfer.position == transfer.total
        } finally { pending.forEach { it.cancel() } }
    }

    /** Persist only successful contiguous parts, then propagate the original server/transport error. */
    private suspend fun commitAvailablePrefix(
        transfer: Transfer, requests: Iterator<Deferred<Part>>, startedAt: Long,
    ): Boolean {
        val prefix = mutableListOf<Part>()
        while (requests.hasNext()) {
            try {
                prefix += requests.next().await()
            } catch (failure: IOException) {
                if (prefix.isNotEmpty() && !transfer.commit(prefix, startedAt)) return false
                throw failure
            }
        }
        return prefix.isNotEmpty() && transfer.commit(prefix, startedAt)
    }

    /**
     * Download managed episodes as verified byte intervals. The next sequential gap keeps
     * filling in order, while a reserved player seek can use the spare connection immediately.
     */
    internal suspend fun receivePrioritized(
        transfer: Transfer,
        session: ProgressiveDownloadSession,
        elapsedMillis: () -> Long,
        connections: Int,
        blockBytes: Long,
    ): Boolean = coroutineScope {
        require(blockBytes in 1..Int.MAX_VALUE.toLong())
        val maximum = connections.coerceIn(1, DOWNLOAD_MAX_HTTP_CONNECTIONS)
        val active = linkedMapOf<ProgressiveByteRange, ActiveRequest>()
        try {
            while (!session.isComplete(transfer.total)) {
                ensureActive()
                if (!transfer.isDownloadingNow()) return@coroutineScope false

                while (active.size < maximum) {
                    val urgent = session.reserveUrgent(blockBytes)
                    val next = urgent ?: session.reserveSequential(transfer.total, blockBytes)
                    if (next == null) break
                    active[next] = ActiveRequest(next, urgent != null,
                        async(Dispatchers.IO) { transfer.read(next.start until next.endExclusive) })
                }

                if (active.isEmpty()) {
                    delay(50)
                    continue
                }
                val finished = select<ActiveRequest?> {
                    active.values.forEach { request -> request.result.onAwait { request } }
                    session.urgentSignals.onReceive { null }
                }
                if (finished == null) continue
                val part = finished.result.await()
                val range = ProgressiveByteRange(part.offset, part.offset + part.bytes.size)
                active.remove(range)
                val committedAt = elapsedMillis()
                try {
                    if (transfer.commitRange(part, committedAt, session)) continue
                    session.release(range)
                    return@coroutineScope false
                } catch (error: Exception) {
                    session.release(range)
                    throw error
                }
            }
            true
        } finally {
            active.forEach { (range, request) ->
                request.result.cancel()
                session.release(range)
            }
        }
    }

    private data class ActiveRequest(
        val range: ProgressiveByteRange,
        val urgent: Boolean,
        val result: Deferred<Part>,
    )

    /** Common transport and checkpoint boundary for the wave receiver and its JVM experiments. */
    internal class Transfer(
        private val url: String,
        private val headers: Map<String, String>,
        start: Long,
        val total: Long,
        private val validator: String,
        private val limiter: DownloadChunkPacer,
        private val expectedResource: String?,
        private val redirectCookieProvider: ((String) -> String?)? = null,
        val isDownloading: () -> Boolean,
        private val write: (ByteArray) -> Unit,
        private val sync: () -> Unit,
        private val publish: (position: Long, bytes: Long, time: Long) -> Unit,
        private val isDownloadingStrict: () -> Boolean = isDownloading,
        private val useOkHttp: Boolean = false,
        private val transferProxy: DownloadTransferProxy? = null,
        private val browserProfileBound: Boolean = false,
        private val writeAt: ((Long, ByteArray) -> Unit)? = null,
        private val onSparseCommit: ((Part, Long, Long) -> Unit)? = null,
        private val afterProgressivePrefix: ((Long) -> Unit)? = null,
        private val allowMediaHttpDowngrade: Boolean = false,
        private val followRedirects: Boolean = true,
        private val beginInspection: ((Long, Long) -> DownloadRangeInspection.Reading?)? = null,
        private val pacerForHosts: ((Iterable<String>) -> DownloadChunkPacer)? = null,
        private val hostConnections: DownloadHostAdmission? = null,
        private val originUserAgent: String? = null,
        private val onBodyBytesRead: ((Int) -> Unit)? = null,
        private val beforeBodyRead: ((immediately: Boolean) -> Unit)? = null,
    ) {
        var position = start
            private set
        private val expectedKey = expectedResource?.let { ResolvedDownloadResource.key(url, it) }
        private val reusableAsset = java.util.concurrent.atomic.AtomicReference(expectedResource?.takeIf {
            followRedirects && RangeFallbackCheckpoint.strong(validator) && ResolvedDownloadResource.publicGitHubAsset(url, it) != null
        })

        fun isDownloadingNow(): Boolean = isDownloadingStrict()

        suspend fun read(range: LongRange): Part {
            currentCoroutineContext().ensureActive()
            if (!isDownloading()) throw Paused()
            beforeBodyRead?.invoke(true)
            val offset = range.first
            val end = range.last
            val responseHosts = pacerForHosts?.let { linkedSetOf(DownloadHttp.validateUrl(url).host) }
            suspend fun open(target: String): DownloadHttpResponse = try {
                beforeBodyRead?.invoke(true)
                DownloadHttp.connectTransfer(
                    target, headers, offset, validator, end,
                    allowMediaHttpDowngrade = allowMediaHttpDowngrade && target == url,
                    redirectCookieProvider = redirectCookieProvider, useOkHttp = useOkHttp,
                    transferProxy = transferProxy,
                    browserProfileBound = browserProfileBound,
                    onRedirectHost = responseHosts?.let { hosts -> { redirectHost -> hosts.add(redirectHost) } },
                    hostConnections = hostConnections, originUserAgent = originUserAgent, credentialOrigin = url, followRedirects = followRedirects,
                    stillActive = isDownloading,
                )
            } catch (_: DownloadHostWaitStopped) { throw Paused() }
            val cachedAsset = reusableAsset.get()
            val response = if (cachedAsset == null) open(url) else {
                val cached = open(cachedAsset)
                // Reacquire a possibly expired signed URL from the original source.
                // Close first to release the slot; never retry a server rate limit here.
                if (cached.connection.responseCode in setOf(401, 403, 404, 410)) {
                    cached.close()
                    reusableAsset.compareAndSet(cachedAsset, null)
                    open(url)
                } else cached
            }
            val connection = response.connection
            var inspected: DownloadRangeInspection.Reading? = null
            try {
                responseHosts?.add(connection.url.host)
                val bodyPacer = responseHosts?.let { pacerForHosts?.invoke(it) } ?: limiter
                val status = connection.responseCode
                if (status in setOf(401, 403, 404, 410)) throw Refused(status)
                if (status in setOf(408, 425, 429) || status >= 500)
                    throw DownloadRetryableHttpFailure(status, connection.getHeaderField("Retry-After"))
                if (expectedKey != null && ResolvedDownloadResource.key(url, connection.url.toString()) != expectedKey)
                    throw IOException("Destino da faixa mudou")
                val responseRange = DownloadHttp.range(connection.getHeaderField("Content-Range"))
                if (status != 206 || responseRange?.start != offset || responseRange.end != end ||
                    responseRange.total != total || connection.getHeaderField("ETag") != validator
                ) throw IOException("Servidor não confirmou as faixas paralelas")
                if (connection.getHeaderField("Content-Encoding")?.let { it != "identity" } == true)
                    throw IOException("Representação comprimida")

                if (followRedirects && expectedKey != null && RangeFallbackCheckpoint.strong(validator) &&
                    ResolvedDownloadResource.publicGitHubAsset(url, connection.url.toString()) == expectedKey) {
                    reusableAsset.compareAndSet(null, connection.url.toString())
                }

                inspected = beginInspection?.invoke(offset, end + 1)
                val bytes = ByteArray((end - offset + 1).toInt())
                var read = 0
                beforeBodyRead?.invoke(true)
                connection.inputStream.use { input ->
                    while (read < bytes.size) {
                        currentCoroutineContext().ensureActive()
                        if (!isDownloading()) throw Paused()
                        beforeBodyRead?.invoke(false)
                        val readSize = bodyPacer.readSize(bytes.size - read)
                        val count = try {
                            input.read(bytes, read, readSize)
                        } catch (failure: EOFException) {
                            throw IncompleteBody(failure)
                        } catch (failure: java.net.ProtocolException) {
                            // Some engines report premature EOF as a protocol error in the
                            // body. Only classify it here, after matching range and ETag,
                            // while reading bytes that still won't be committed.
                            throw IncompleteBody(failure)
                        }
                        if (count < 0) throw IncompleteBody()
                        if (count > 0) onBodyBytesRead?.invoke(count)
                        bodyPacer.consume(count)
                        read += count
                    }
                    beforeBodyRead?.invoke(false)
                    if (input.read() != -1) {
                        onBodyBytesRead?.invoke(1)
                        throw IOException("Faixa maior que o esperado")
                    }
                }
                return Part(offset, bytes)
            } finally {
                try { response.close() } finally { DownloadRangeInspection.end(inspected) }
            }
        }

        suspend fun commit(parts: List<Part>, time: Long): Boolean {
            currentCoroutineContext().ensureActive()
            if (!isDownloadingNow()) return false
            var end = position
            for (part in parts) {
                check(part.offset == end)
                write(part.bytes)
                end += part.bytes.size
            }
            sync()
            val beginning = position
            position = end
            publish(end, end - beginning, time)
            return true
        }

        suspend fun commitRange(part: Part, time: Long, availability: ProgressiveDownloadSession): Boolean {
            currentCoroutineContext().ensureActive()
            if (!isDownloadingNow()) return false
            val end = part.offset + part.bytes.size
            require(part.offset >= 0L && end <= total && end > part.offset)
            val range = ProgressiveByteRange(part.offset, end)
            check(!availability.committedRanges().any { it.start < end && range.start < it.endExclusive }) {
                "Faixa progressiva duplicada"
            }
            (writeAt ?: throw IllegalStateException("Destino não permite escrita posicionada"))(part.offset, part.bytes)
            sync()
            if (!isDownloadingNow()) return false
            val previousPrefix = availability.contiguousBytes()
            val previousBytes = availability.committedBytes()
            availability.publishCommitted(range, total)
            val nowPrefix = availability.contiguousBytes()
            position = nowPrefix
            onSparseCommit?.invoke(part, previousPrefix, nowPrefix)
            publish(nowPrefix, (availability.committedBytes() - previousBytes).coerceAtLeast(0L), time)
            if (nowPrefix > previousPrefix) {
                // Player capture validation only sees the exact synced prefix, never sparse file length.
                afterProgressivePrefix?.invoke(nowPrefix)
            }
            return true
        }
    }

    internal class Part(val offset: Long, val bytes: ByteArray)
    class IncompleteBody(cause: IOException? = null) : IOException("Faixa incompleta", cause)
    class Paused : IOException()
    class Refused(val status: Int) : IOException()
}
