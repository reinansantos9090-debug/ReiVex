package com.reivex.browser.downloads

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File
import java.io.IOException

/** Only automatic browser captures are gated. Probe local bytes, never make another network request. */
internal object DownloadCaptureGuard {
    data class Facts(val duration: Double,val width: Int,val height: Int,val rotation: Int)
    class Rejected(message: String): IOException(message)
    private fun facts(context: Context,file: File?,uri: Uri?): Facts? =
        metadataRetrieverFacts(context,file,uri) ?: extractorFacts(context,file,uri)

    private fun metadataRetrieverFacts(context: Context,file: File?,uri: Uri?): Facts? {
        val retriever=runCatching {MediaMetadataRetriever()}.getOrNull() ?: return null
        return try {
            if(file!=null)retriever.setDataSource(file.path)
            else {require(uri?.scheme in setOf("file","content"));retriever.setDataSource(context,uri!!)}
            val duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toDoubleOrNull()?.div(1000) ?: return null
            val width=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            val height=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rotation=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if(duration>0 && width>0 && height>0)Facts(duration,width,height,rotation) else null
        } catch(_: Exception) {null} finally {runCatching {retriever.release()}}
    }

    /**
     * Some Android media stacks expose MPEG-TS or fragmented MP4 track
     * metadata through MediaExtractor even when MediaMetadataRetriever cannot
     * read the same completed file. Use it as a compatibility fallback.
     */
    private fun extractorFacts(context: Context,file: File?,uri: Uri?): Facts? {
        val extractor=runCatching {android.media.MediaExtractor()}.getOrNull() ?: return null
        return try {
            if(file!=null) extractor.setDataSource(file.path)
            else {
                require(uri?.scheme in setOf("file","content"))
                extractor.setDataSource(context,uri!!,null)
            }
            for(index in 0 until extractor.trackCount) {
                val format=extractor.getTrackFormat(index)
                if(!format.getString(android.media.MediaFormat.KEY_MIME).orEmpty().startsWith("video/")) continue
                val durationUs=runCatching {format.getLong(android.media.MediaFormat.KEY_DURATION)}.getOrNull()
                    ?: continue
                val width=runCatching {format.getInteger(android.media.MediaFormat.KEY_WIDTH)}.getOrNull() ?: continue
                val height=runCatching {format.getInteger(android.media.MediaFormat.KEY_HEIGHT)}.getOrNull() ?: continue
                val rotation=runCatching {format.getInteger(android.media.MediaFormat.KEY_ROTATION)}.getOrDefault(0)
                if(durationUs>0L && width>0 && height>0)
                    return Facts(durationUs/1_000_000.0,width,height,rotation)
            }
            null
        } catch(_: Exception) {
            null
        } finally {
            runCatching {extractor.release()}
        }
    }
    fun probe(context: Context,store: DownloadStore,id: String,source: Uri,bytes: Long,complete: Boolean = false) {
        val item=store.get(id) ?: return
        if(!item.json.has("playerCapture") || item.json.optBoolean("captureApproved"))return
        val stage=item.json.optInt("captureProbeStage")
        val thresholds=longArrayOf(256L*1024,2L*1024*1024,16L*1024*1024,128L*1024*1024)
        if(!complete && (stage>=thresholds.size || bytes<thresholds[stage]))return
        store.mutate(id){it.put("captureProbeStage",stage+1)}
        val actual=if(source.scheme=="file") facts(context,File(source.path.orEmpty()),null) else facts(context,null,source)
        val expected=PlayerMediaCandidate.parseStoredEvidence(item.json.getJSONObject("playerCapture"))
            ?: throw Rejected("A evidência de captura do player não é válida.")
        val dimensionsMatch=actual!=null && PlayerMediaCandidate.dimensionsMatch(expected,actual.width,actual.height,actual.rotation)
        val matches=actual!=null && dimensionsMatch && PlayerMediaCandidate.durationMatches(expected.duration,actual.duration)
        if(actual!=null && (!dimensionsMatch || (complete && !matches)))
            throw Rejected("O vídeo recebido não corresponde à duração ou ao formato exibido no player. Use o link do próprio site.")
        if(actual==null && complete)throw Rejected("Não foi possível confirmar o vídeo capturado. Use o link do download do próprio site.")
        if(matches)approve(context,store,id)
    }
    /**
     * A matching HLS playlist is only preliminary evidence. Do not mark the
     * capture approved until the completed local media has also passed
     * MediaMetadataRetriever duration and dimensions checks in probe().
     */
    fun approveHls(context: Context,store: DownloadStore,id: String,duration: Double) {
        val item=store.get(id) ?: return
        val capture=item.json.optJSONObject("playerCapture") ?: return
        val expected=PlayerMediaCandidate.parseStoredEvidence(capture)
            ?: throw Rejected("A evidência de captura do player não é válida.")
        if(!PlayerMediaCandidate.durationMatches(expected.duration,duration))
            throw Rejected("A playlist não corresponde à duração do vídeo no player.")
        store.mutate(id) {
            it.put("capturePlaylistDuration", duration)
            it.put("captureApproved", false)
        }
    }
    private fun approve(context: Context,store: DownloadStore,id: String) {
        val item=store.get(id) ?: return
        if(item.state !in DownloadState.pending && item.state!="PAUSED")return
        store.mutate(id){it.put("captureApproved",true)}
    }

}
