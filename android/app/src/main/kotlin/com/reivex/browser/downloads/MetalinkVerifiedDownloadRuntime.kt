package com.reivex.browser.downloads

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import okhttp3.Call
import org.json.JSONObject

/** Narrow opt-in: newly reserved app-private output, HTTPS only, no preview or cross-origin credentials. */
internal object MetalinkVerifiedDownloadRuntime {
    private const val MAX_PIECE = 4L * 1024 * 1024
    private const val RESERVE = 32L * 1024 * 1024

    data class Plan(
        val sources: List<String>,
        val table: MetalinkPieceTable,
        val binding: MetalinkVerifiedPrefixCheckpoint,
    )

    fun plan(item: DownloadItem, secret: JSONObject): Plan? {
        if (item.json.optString("destination").isNotBlank() || item.output.isNotBlank() ||
            item.json.optString("transferUri").isNotBlank() || item.json.optBoolean("restart") ||
            item.json.optBoolean("hls") || item.json.optBoolean("adaptiveDash") ||
            item.json.has("playerCapture") || secret.has(DOWNLOAD_WEBDAV_SCOPE) ||
            secret.optBoolean("browserProfileBound") || secret.optJSONObject("headers")?.length() != 0
        ) return null
        val array = secret.optJSONArray("metalinkSources") ?: return null
        if (array.length() !in 2..MetalinkMirrorPolicy.MAX_SOURCES) return null
        val sources = (0 until array.length()).map { index ->
            (array.opt(index) as? String)?.takeIf(MetalinkVerifiedPieceFetcher::acceptsReviewedSource) ?: return null
        }.distinct()
        if (sources.size < 2 || sources.first() != secret.optString("url")) return null
        val hash = item.json.optString("expectedHash")
        val algorithm = item.json.optString("hashType")
        val reference = MetalinkPieceReference.decode(secret.optJSONObject(METALINK_PIECE_REFERENCE),
            item.json.optLong("detectedSize"), algorithm, hash) ?: return null
        if (reference.table.pieceLength > MAX_PIECE) return null
        val binding = MetalinkVerifiedPrefixCheckpoint.bind(item.generation, reference, algorithm, hash) ?: return null
        return Plan(sources, reference.table, binding)
    }

    /** Must run while the caller owns the single runner and has claimed this exact row. */
    fun reserve(store: DownloadStore, initial: DownloadItem): DownloadItem? {
        if (initial.json.hasVerifiedMetalinkOutput() || initial.bytes != 0L || initial.total > 0L ||
            store.partial(initial.id).exists()
        ) return null
        val file = store.verifiedMetalinkFile(initial.id)
        if (!file.createNewFile()) return null
        var claimed = false
        try {
            val row = store.mutate(initial.id) {
                if (!sameActive(it, initial) || it.optLong("bytes") != 0L || it.optLong("total", -1) > 0L ||
                    it.optBoolean("restart") || it.optBoolean("transferCleanupPending") ||
                    it.optString("transferUri").isNotBlank() || it.optString("destination").isNotBlank() ||
                    it.optString("output").isNotBlank() || it.hasVerifiedMetalinkOutput()
                ) return@mutate
                it.put(METALINK_PRIVATE_OWNER, initial.generation)
            }
            claimed = ownedBy(row.json, initial)
            return row.takeIf { claimed }
        } finally {
            if (!claimed) file.delete()
        }
    }

    private fun sameActive(row: JSONObject, item: DownloadItem): Boolean =
        row.optString("state") == "DOWNLOADING" && row.optLong("generation", -1) == item.generation &&
            row.optString("signature") == item.json.optString("signature")

    private fun ownedBy(row: JSONObject, item: DownloadItem): Boolean =
        sameActive(row, item) && row.verifiedMetalinkOwnerGeneration() == item.generation &&
            row.optString("transferUri").isBlank() && row.optString("destination").isBlank() &&
            row.optString("output").isBlank() && !row.optBoolean("restart")

    suspend fun run(
        context: Context, store: DownloadStore, item: DownloadItem, target: DownloadTransferFile, plan: Plan,
        pacers: DownloadDomainRatePacerFactory, hosts: DownloadHostConnections?, bodyHistory: DownloadBodyByteHistory,
    ): MetalinkVerifiedTransfer.Result =
        MetalinkScratchLease.open(context.cacheDir).use { lease ->
            runWithLease(lease.directory, store, item, target, plan, pacers, hosts, bodyHistory)
        }

    private suspend fun runWithLease(
        stageParent: File, store: DownloadStore, item: DownloadItem, target: DownloadTransferFile, plan: Plan,
        pacers: DownloadDomainRatePacerFactory, hosts: DownloadHostConnections?, bodyHistory: DownloadBodyByteHistory,
    ): MetalinkVerifiedTransfer.Result {
        val caller = currentCoroutineContext()
        fun stillActive(): Boolean = store.get(item.id)?.json?.let { ownedBy(it, item) } == true
        fun checkActive() {
            caller.ensureActive()
            if (!stillActive()) throw DownloadHostWaitStopped()
        }
        val approved = plan.sources.toSet()
        val output = object : MetalinkVerifiedTransfer.OwnedOutput {
            override fun length() = target.size()
            override fun openFromStart() = target.inputStream()
            override fun truncateAndSync(length: Long) = target.open().use {
                checkActive()
                it.setLength(length)
                it.sync()
            }

            override fun appendAndSync(stage: MetalinkVerifiedPieceStage): Long = target.open().use { out ->
                checkActive()
                check(out.length() == stage.range.first) { "O arquivo privado mudou durante a transferência." }
                out.seek(stage.range.first)
                val buffer = ByteArray(64 * 1024)
                var remaining = stage.sizeBytes
                while (remaining > 0) {
                    checkActive()
                    val n = stage.input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                    if (n <= 0) throw IOException("A parte verificada ficou indisponível.")
                    out.write(buffer, 0, n)
                    remaining -= n
                }
                if (stage.input.read() != -1) throw IOException("A parte verificada mudou de tamanho.")
                checkActive()
                out.sync()
                out.length()
            }
        }
        val raw = item.json.opt(METALINK_PREFIX_CHECKPOINT)
        if (raw != null && raw !is String) return MetalinkVerifiedTransfer.Result.UNTRUSTED_PARTIAL
        return MetalinkVerifiedTransfer.run(plan.binding, plan.table, raw as? String, item.bytes, plan.sources.size,
            output, ::checkActive, { sourceIndex, pieceIndex ->
                val source = plan.sources[sourceIndex]
                val host = URI(source).host
                val permit = hosts?.acquire(host, ::stillActive)
                try {
                    val budget = (minOf(stageParent.usableSpace, target.legacyFile.parentFile?.usableSpace ?: 0L) -
                        RESERVE).coerceAtLeast(0L) / 2
                    fetchWithCancellation(source, approved, plan.table, pieceIndex, stageParent, budget, pacers.forHost(host),
                        bodyHistory, ::stillActive, ::checkActive)
                } finally {
                    permit?.close()
                }
            },
        ) { previous, next, oldBytes, newBytes ->
            val saved = store.mutate(item.id) {
                if (!ownedBy(it, item) || it.optLong("bytes") != oldBytes ||
                    it.opt(METALINK_PREFIX_CHECKPOINT) != previous) return@mutate
                it.put(METALINK_PREFIX_CHECKPOINT, next).put("bytes", newBytes).put("total", plan.table.fileSize)
                    .put("speed", 0L)
            }
            ownedBy(saved.json, item) && saved.json.opt(METALINK_PREFIX_CHECKPOINT) == next && saved.bytes == newBytes
        }
    }

    private suspend fun fetchWithCancellation(
        source: String, approved: Set<String>, table: MetalinkPieceTable, index: Int, stageParent: File,
        budget: Long, pacer: DownloadChunkPacer, bodyHistory: DownloadBodyByteHistory, stillActive: () -> Boolean,
        checkActive: () -> Unit,
    ): MetalinkVerifiedPieceFetcher.Result {
        val produced = AtomicReference<MetalinkVerifiedPieceStage?>()
        var failure: Throwable? = null
        try {
            val result = coroutineScope {
                val currentCall = AtomicReference<Call?>()
                val watcher = launch(Dispatchers.IO) {
                    while (isActive) {
                        delay(250)
                        if (!stillActive()) {
                            currentCall.get()?.cancel()
                            return@launch
                        }
                    }
                }
                try {
                    runInterruptible(Dispatchers.IO) {
                        MetalinkVerifiedPieceFetcher.fetch(source, approved, table, index, stageParent, budget,
                            onBodyRead = { count ->
                                bodyHistory.record(count)
                                checkActive()
                                if (pacer.rateLimited) runBlocking { pacer.consume(count) }
                                checkActive()
                            },
                            onCallCreated = { currentCall.set(it); if (!stillActive()) it.cancel() },
                            checkActive = checkActive,
                        ).also { if (it is MetalinkVerifiedPieceFetcher.Result.Ready) produced.set(it.stage) }
                    }
                } finally {
                    watcher.cancel()
                    currentCall.get()?.cancel()
                }
            }
            // Cancellation while leaving the child scope must not lose an open stage.
            checkActive()
            produced.set(null)
            return result
        } catch (cause: Throwable) {
            failure = cause
            throw cause
        } finally {
            try {
                produced.getAndSet(null)?.close()
            } catch (error: IOException) {
                failure?.addSuppressed(error) ?: throw error
            }
        }
    }
}
