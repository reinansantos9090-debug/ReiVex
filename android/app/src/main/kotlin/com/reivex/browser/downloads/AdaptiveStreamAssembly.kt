package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.os.StatFs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

internal const val ADAPTIVE_OUTPUT_FORMAT = "adaptiveOutputFormat"
private const val ADAPTIVE_STAGE = "adaptiveStage"
internal class AdaptiveTransferPaused : IOException()

/**
 * Staging for split VOD. Each initialization/segment is appended and fsynced
 * independently; the DB checkpoint is advanced only after the bytes are durable.
 * The directory is private to the app and keyed by the queue UUID.
 */
internal class AdaptiveStreamAssembly(
    private val context: Context,
    private val store: DownloadStore,
    private val id: String,
    private val target: DownloadTransferFile,
    private val format: StreamOutputFormat,
    private val hls: Boolean,
) {
    private val statePoller = DownloadStatePoller(
        checkState = { store.get(id)?.state == "DOWNLOADING" },
        elapsedMillis = android.os.SystemClock::elapsedRealtime,
    )
    private val stageDirectory = File(store.directory, ".adaptive-$id")
    private var preparedFingerprint: String? = null
    private var preparedGeneration: Long = -1L

    suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        if (store.get(id)?.state != "DOWNLOADING") throw AdaptiveTransferPaused()
    }

    suspend fun assemble(
        duration: Double,
        fingerprint: String,
        trackPartCounts: List<Int>,
        stage: suspend (File, AdaptiveStreamAssembly) -> List<StreamMuxInput>,
    ): Boolean {
        require(fingerprint.matches(Regex("[a-f0-9]{64}")))
        require(trackPartCounts.isNotEmpty() && trackPartCounts.all { it > 0 })
        prepareStage(fingerprint, trackPartCounts)
        try {
            checkActive()
            val inputs = stage(stageDirectory, this)
            checkActive()
            val output = File(stageDirectory, "output.${format.extension}")
            if (output.exists() && !output.delete())
                throw IOException("Não foi possível limpar a montagem adaptativa anterior.")
            val stagedBytes = inputs.sumOf { File(it.path).length() }
            val available = runCatching { StatFs(stageDirectory.absolutePath).availableBytes }.getOrNull()
            if (available != null && (available < stagedBytes || available - stagedBytes < 16L*1024*1024))
                throw DownloadStorageFailure(IOException("Espaço insuficiente para montar as faixas da transmissão."))
            require(DownloadFfmpegRemux.tryAssemble(context, inputs, Uri.fromFile(output), format)) {
                "As faixas desta transmissão não puderam ser preservadas em ${format.extension.uppercase()}."
            }
            checkActive()
            val length = output.length()
            require(length > 0L) { "Contêiner adaptativo vazio" }
            DownloadCaptureGuard.approveHls(context, store, id, duration)
            checkActive()
            target.open().use { file ->
                file.setLength(0)
                file.seek(0)
                try {
                    var copied = 0L
                    output.inputStream().use { input ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            checkBlock()
                            val count = input.read(buffer)
                            if (count < 0) break
                            file.write(buffer, 0, count)
                            copied += count
                        }
                    }
                    if (copied != length) throw IOException("Contêiner adaptativo incompleto")
                    file.sync()
                    checkActive()
                } catch (error: Exception) {
                    file.setLength(0)
                    file.sync()
                    throw error
                }
            }
            store.mutate(id) { json ->
                if (json.optString("state") != "DOWNLOADING" ||
                    json.optLong("generation") != preparedGeneration) throw AdaptiveTransferPaused()
                val name = DownloadContainerDetector.outputName(json.optString("name"), format.extension)
                json.put("name", name).put("mime", format.mime).put("bytes", length).put("total", length)
                    .put("speed", 0).put("serverNameResolved", true).put(ADAPTIVE_OUTPUT_FORMAT, format.name)
                    .remove(ADAPTIVE_STAGE)
                if (hls) {
                    json.put("hls", true).put("hlsCount", 1).put("hlsIndex", 1).remove("hlsFingerprint")
                    json.put("hlsDurationUs", (duration * 1_000_000.0).toLong())
                } else json.put("adaptiveDash", true)
                if (json.optLong("episodeId") == 0L)
                    json.put("virtualUri", "content://${context.packageName}.downloads/$id/${Uri.encode(name)}")
            }
            stageDirectory.deleteRecursively()
            return true
        } catch (_: AdaptiveTransferPaused) {
            return false
        }
    }

    /**
     * Downloads one rendition serially. If the process dies, a file can contain
     * bytes beyond the last DB checkpoint; those bytes are truncated before
     * resuming. A checkpoint never points beyond fsynced content.
     */
    suspend fun stageTrack(
        trackIndex: Int,
        partCount: Int,
        fetchPart: suspend (partIndex: Int, output: OutputStream) -> Unit,
    ): File {
        check(trackIndex in 0 until trackCount())
        val initial = store.get(id) ?: throw IOException("Download não encontrado")
        val root = initial.json.optJSONObject(ADAPTIVE_STAGE)
            ?: throw IOException("Checkpoint adaptativo indisponível")
        check(root.optString("fingerprint") == preparedFingerprint &&
            root.optLong("generation") == preparedGeneration &&
            root.optInt("trackCount") == trackCount()) {
            "A origem da transmissão mudou; o checkpoint não pode ser reutilizado."
        }
        val entries = root.optJSONArray("tracks") ?: throw IOException("Checkpoint de faixas inválido")
        val entry = entries.optJSONObject(trackIndex) ?: throw IOException("Checkpoint da faixa inválido")
        if (entry.optInt("partCount", -1) != partCount)
            throw IOException("A quantidade de partes da faixa mudou.")
        val file = File(stageDirectory, "track-$trackIndex.part")
        var nextPart = entry.optInt("nextPart").coerceAtLeast(0)
        var committedBytes = entry.optLong("bytes").coerceAtLeast(0L)
        if (nextPart > partCount || (file.exists() && file.length() < committedBytes) ||
            (!file.exists() && committedBytes > 0L)
        ) {
            val previousNextPart = entry.optInt("nextPart")
            nextPart = 0
            committedBytes = 0L
            RandomAccessFile(file, "rw").use { it.setLength(0L); it.fd.sync() }
            updateTrackCheckpoint(trackIndex, previousNextPart, 0, 0L)
        } else {
            RandomAccessFile(file, "rw").use {
                it.setLength(committedBytes)
                it.fd.sync()
            }
        }

        while (nextPart < partCount) {
            checkActive()
            val before = committedBytes
            try {
                FileOutputStream(file, true).use { output ->
                    fetchPart(nextPart, output)
                    output.flush()
                    output.fd.sync()
                }
            } catch (error: Throwable) {
                runCatching {
                    RandomAccessFile(file, "rw").use { partial ->
                        partial.setLength(before)
                        partial.fd.sync()
                    }
                }
                throw error
            }
            val after = file.length()
            if (after <= before) throw IOException("Parte adaptativa vazia")
            updateTrackCheckpoint(trackIndex, nextPart, nextPart + 1, after)
            committedBytes = after
            nextPart++
        }
        return file
    }

    private fun trackCount(): Int = store.get(id)?.json?.optJSONObject(ADAPTIVE_STAGE)
        ?.optInt("trackCount", 0) ?: 0

    private fun updateTrackCheckpoint(
        trackIndex: Int, expectedNextPart: Int, nextPart: Int, bytes: Long,
    ) {
        store.mutate(id) { row ->
            if (row.optString("state") != "DOWNLOADING" ||
                row.optLong("generation") != preparedGeneration) throw AdaptiveTransferPaused()
            val root = row.optJSONObject(ADAPTIVE_STAGE)
                ?: throw IOException("Checkpoint adaptativo removido")
            check(root.optString("fingerprint") == preparedFingerprint &&
                root.optLong("generation") == preparedGeneration) {
                "A origem da transmissão mudou durante a gravação."
            }
            val tracks = root.optJSONArray("tracks") ?: throw IOException("Checkpoint de faixas inválido")
            val track = tracks.optJSONObject(trackIndex) ?: throw IOException("Checkpoint da faixa inválido")
            check(track.optInt("nextPart") == expectedNextPart) {
                "O checkpoint da faixa foi atualizado por outra transferência."
            }
            track.put("nextPart", nextPart).put("bytes", bytes)
        }
    }

    private fun prepareStage(fingerprint: String, partCounts: List<Int>) {
        val current = store.get(id) ?: throw IOException("Download não encontrado")
        if (current.state != "DOWNLOADING") throw AdaptiveTransferPaused()
        val generation = current.generation
        val old = current.json.optJSONObject(ADAPTIVE_STAGE)
        val oldTracks = old?.optJSONArray("tracks")
        val canReuse = old != null &&
            old.optString("fingerprint") == fingerprint &&
            old.optLong("generation") == generation &&
            old.optInt("trackCount") == partCounts.size &&
            oldTracks != null && oldTracks.length() == partCounts.size &&
            partCounts.indices.all { index ->
                val entry = oldTracks.optJSONObject(index)
                val file = File(stageDirectory, "track-$index.part")
                entry != null && entry.optInt("partCount", -1) == partCounts[index] &&
                    entry.optInt("nextPart") in 0..partCounts[index] &&
                    entry.optLong("bytes") >= 0L &&
                    ((entry.optInt("nextPart") == 0 && entry.optLong("bytes") == 0L) ||
                        (entry.optInt("nextPart") > 0 && entry.optLong("bytes") > 0L &&
                            file.isFile && file.length() >= entry.optLong("bytes")))
            }

        if (!canReuse) {
            stageDirectory.deleteRecursively()
            if (!stageDirectory.mkdirs() && !stageDirectory.isDirectory)
                throw IOException("Não foi possível preparar as faixas locais")
            val tracks = JSONArray()
            partCounts.forEach { count ->
                tracks.put(JSONObject().put("partCount", count).put("nextPart", 0).put("bytes", 0L))
            }
            val checkpoint = JSONObject().put("fingerprint", fingerprint).put("generation", generation)
                .put("trackCount", partCounts.size).put("tracks", tracks)
            store.mutate(id) { row ->
                if (row.optString("state") != "DOWNLOADING" || row.optLong("generation") != generation)
                    throw AdaptiveTransferPaused()
                row.put(ADAPTIVE_STAGE, checkpoint)
            }
        } else {
            if (!stageDirectory.isDirectory && !stageDirectory.mkdirs())
                throw IOException("Não foi possível reabrir as faixas locais")
            for (index in partCounts.indices) {
                val bytes = oldTracks!!.getJSONObject(index).optLong("bytes")
                RandomAccessFile(File(stageDirectory, "track-$index.part"), "rw").use {
                    it.setLength(bytes)
                    it.fd.sync()
                }
            }
        }
        preparedFingerprint = fingerprint
        preparedGeneration = generation
    }

    suspend fun copyPart(
        input: InputStream, output: OutputStream, limit: Long, pacer: DownloadChunkPacer? = null,
        beforeBody: ((Boolean) -> Unit)? = null,
    ): Long {
        checkActive()
        val buffer = ByteArray(64 * 1024)
        var received = 0L
        while (true) {
            checkBlock()
            beforeBody?.invoke(false)
            val count = input.read(buffer, 0, pacer?.readSize(buffer.size) ?: buffer.size)
            if (count < 0) break
            if (count == 0) continue
            if (count > limit - received) throw IOException("Parte da transmissão excede o limite seguro")
            pacer?.consume(count)
            output.write(buffer, 0, count)
            received += count
        }
        checkActive()
        if (received == 0L) throw IOException("Parte vazia da transmissão")
        return received
    }

    private suspend fun checkBlock() {
        currentCoroutineContext().ensureActive()
        if (!statePoller.isDownloading()) throw AdaptiveTransferPaused()
    }
}
