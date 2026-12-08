package com.reivex.browser.downloads

import android.content.Context
import android.net.Uri
import android.util.Log
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.MediaInformationSession
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** Copies video, audio and subtitle streams to a local pending file/SAF document. */
internal object DownloadFfmpegRemux {
    private const val TAG = "ReiVexFfmpegRemux"
    private const val PROBE_TIMEOUT_MS = 30_000L
    private val lock = Mutex()
    private var closingNative: CompletableDeferred<*>? = null

    suspend fun tryRemux(
        context: Context, input: Uri, destination: Uri, format: StreamOutputFormat = StreamOutputFormat.MP4,
    ): Boolean {
        if (input == destination) return false
        return runRemux(context, listOf(StreamMuxInput(input.toString())), destination, format)
    }

    suspend fun tryAssemble(
        context: Context, inputs: List<StreamMuxInput>, destination: Uri, format: StreamOutputFormat,
    ): Boolean = runRemux(context, inputs, destination, format, staged = true)

    private suspend fun runRemux(
        context: Context, inputs: List<StreamMuxInput>, destination: Uri, format: StreamOutputFormat,
        staged: Boolean = false,
    ): Boolean = lock.withLock {
        try {
            withContext(Dispatchers.IO) {
                if (closingNative?.isCompleted == false) return@withContext false
                closingNative = null
                if (inputs.isEmpty()) return@withContext false
                if (staged && inputs.any { it.demuxer == null || !it.path.startsWith("/") })
                    return@withContext false

                // Each SAF parameter represents one native open. Allocate separate handles
                // for probes and for FFmpeg, and use generated paths for adaptive assembly.
                val probes = inputs.map { input ->
                    val path = inputArgument(context, input, staged) ?: return@withContext false
                    probe(path, input.demuxer) ?: return@withContext false
                }
                val expected = probes.flatMapIndexed { index, probe ->
                    val spec = inputs[index]
                    val kept = probe.streams.filter { track ->
                        track.type in StreamTrackType.entries.map { it.probeName } &&
                            (index == 0 || track.type == spec.required?.probeName)
                    }
                    if (spec.required != null && kept.none { it.type == spec.required.probeName })
                        return@withContext false
                    if (spec.requireEmbeddedAudio && kept.none { it.type == StreamTrackType.AUDIO.probeName })
                        return@withContext false
                    kept
                }
                if (expected.isEmpty()) return@withContext false
                val inputArgs = inputs.map { spec ->
                    val path = inputArgument(context, spec, staged) ?: return@withContext false
                    spec.copy(path = path)
                }
                val output = argument(context, destination, true) ?: return@withContext false
                val counts = probes.mapIndexed { index, probe ->
                    StreamTrackType.entries.filter { index == 0 || it == inputs[index].required }
                        .associateWith { type -> probe.streams.count { it.type == type.probeName } }
                }
                val subtitleConversions = mutableSetOf<Int>()
                if(staged && format == StreamOutputFormat.MP4) {
                    var ordinal = 0
                    inputs.forEachIndexed { index, spec ->
                        val subtitleCount = counts[index][StreamTrackType.SUBTITLE] ?: 0
                        if(subtitleCount == 1 && spec.demuxer == LocalStreamDemuxer.WEBVTT) {
                            val text = File(spec.path).takeIf { it.length() in 1..2L*1024*1024 }
                                ?.readText(Charsets.UTF_8)
                            if(text != null && plainlyTimedWebVtt(text)) subtitleConversions.add(ordinal)
                        }
                        ordinal += subtitleCount
                    }
                }
                val args = StreamRemuxArguments.build(inputArgs, output, format, counts, subtitleConversions)
                val done = CompletableDeferred<Boolean>()
                val session = FFmpegKit.executeWithArgumentsAsync(args, { result ->
                    done.complete(ReturnCode.isSuccess(result.returnCode))
                })
                if (!awaitNative(session.sessionId, done)) return@withContext false
                val checkedPath = argument(context, destination, false) ?: return@withContext false
                val actual = probe(checkedPath) ?: return@withContext false
                val types = actual.format.split(',')
                val correctFormat = if (format == StreamOutputFormat.MP4) "mp4" in types else "matroska" in types
                var ordinal = 0
                val expectedOutput = expected.map { track ->
                    if (track.type == "subtitle" && ordinal++ in subtitleConversions)
                        track.copy(codec = "mov_text") else track
                }
                correctFormat && expectedOutput.groupingBy { it }.eachCount() ==
                    actual.streams.groupingBy { it }.eachCount()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.i(TAG, "Native remux unavailable: " + error.javaClass.simpleName)
            false
        } catch (_: LinkageError) {
            Log.i(TAG, "Native remux libraries unavailable")
            false
        }
    }

    private data class Track(val type: String, val codec: String)
    private data class Probe(val format: String, val streams: List<Track>)

    private suspend fun probe(path: String, demuxer: LocalStreamDemuxer? = null): Probe? {
        val args = buildList {
            addAll(listOf("-v", "error", "-protocol_whitelist", if (path.startsWith("saf:")) "saf,file" else "file",
                "-format_whitelist", LOCAL_STREAM_FORMATS))
            demuxer?.let { addAll(listOf("-f", it.argument)) }
            addAll(listOf("-show_entries", "format=format_name:stream=codec_type,codec_name",
                "-of", "json", "-i", path))
        }.toTypedArray()
        val done = CompletableDeferred<Probe?>()
        val session = MediaInformationSession.create(args) { finished ->
            var parsed: Probe? = null
            try {
                val info = finished.mediaInformation
                if (ReturnCode.isSuccess(finished.returnCode) && info != null) {
                    parsed = Probe(info.format.orEmpty(), info.streams.map { Track(it.type.orEmpty(), it.codec.orEmpty()) })
                }
            } catch (failure: Exception) {
                Log.w(TAG, "Falha ao ler metadados da conversão: ${failure.javaClass.simpleName}")
            } finally {
                done.complete(parsed)
            }
        }
        FFmpegKitConfig.asyncGetMediaInformationExecute(session, 1_000)
        // Bound metadata probing, not the duration of a potentially large remux.
        return withTimeoutOrNull(PROBE_TIMEOUT_MS) { awaitNative(session.sessionId, done) }
    }

    private suspend fun <T> awaitNative(id: Long, done: CompletableDeferred<T>): T = try {
        done.await()
    } catch (cancelled: CancellationException) {
        // Register the fence first: even a failure to signal native cancellation
        // must not allow a second job to start while the first still owns files.
        closingNative = done
        try {
            FFmpegKit.cancel(id)
        } catch (failure: RuntimeException) {
            Log.w(TAG, "Falha ao interromper a conversão: ${failure.javaClass.simpleName}")
        } catch (_: LinkageError) {
            Log.w(TAG, "Cancelamento nativo da conversão indisponível.")
        }
        withContext(NonCancellable) { withTimeoutOrNull(5_000L) { done.await() } }
        throw cancelled
    }

    private fun inputArgument(context: Context, input: StreamMuxInput, staged: Boolean): String? =
        if (staged) input.path else argument(context, Uri.parse(input.path), false)

    private fun argument(context: Context, uri: Uri, output: Boolean): String? =
        when (uri.scheme) {
            "file" -> uri.path?.takeIf { it.startsWith('/') }
            "content" -> if (output) FFmpegKitConfig.getSafParameterForWrite(context, uri)
                else FFmpegKitConfig.getSafParameterForRead(context, uri)
            else -> null
        }?.takeIf(String::isNotBlank)
}
