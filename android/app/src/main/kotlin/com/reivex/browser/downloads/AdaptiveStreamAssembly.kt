package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.os.StatFs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal const val ADAPTIVE_OUTPUT_FORMAT = "adaptiveOutputFormat"
internal class AdaptiveTransferPaused : IOException()

/** Staging for split VOD only. The regular HLS segment checkpoint stays in DownloadHls. */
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

    suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        if (store.get(id)?.state != "DOWNLOADING") throw AdaptiveTransferPaused()
    }

    suspend fun assemble(duration: Double, stage: suspend (File) -> List<StreamMuxInput>): Boolean {
        val directory = File.createTempFile("adaptive-", ".part", context.cacheDir)
        if (!directory.delete() || !directory.mkdir()) throw IOException("Não foi possível preparar as faixas locais")
        try {
            checkActive()
            val inputs = stage(directory)
            checkActive()
            val output = File(directory, "output.${format.extension}")
            val stagedBytes = inputs.sumOf { File(it.path).length() }
            val available = runCatching { StatFs(directory.absolutePath).availableBytes }.getOrNull()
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
                if (json.optString("state") != "DOWNLOADING") throw AdaptiveTransferPaused()
                val name = DownloadContainerDetector.outputName(json.optString("name"), format.extension)
                json.put("name", name).put("mime", format.mime).put("bytes", length).put("total", length)
                    .put("speed", 0).put("serverNameResolved", true).put(ADAPTIVE_OUTPUT_FORMAT, format.name)
                if (hls) {
                    json.put("hls", true).put("hlsCount", 1).put("hlsIndex", 1).remove("hlsFingerprint")
                    json.put("hlsDurationUs", (duration * 1_000_000.0).toLong())
                } else json.put("adaptiveDash", true)
                if (json.optLong("episodeId") == 0L)
                    json.put("virtualUri", "content://${context.packageName}.downloads/$id/${Uri.encode(name)}")
            }
            runCatching { target.syncName() }
            return true
        } catch (_: AdaptiveTransferPaused) {
            return false
        } finally {
            // Renditions and output are private temporary files, never a published download.
            if (DownloadAdvancedPreferences(context).enabled(AdvancedDownloadFlag.CLEAN_LATER)) {
                directory.listFiles().orEmpty().forEach { DownloadAdvancedCleanup.defer(context, it) }
                directory.delete()
            } else directory.deleteRecursively()
        }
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
