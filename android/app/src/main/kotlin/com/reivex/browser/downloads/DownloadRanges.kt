package com.reivex.browser.downloads

import kotlinx.coroutines.*
import java.io.IOException

/** Small parallel waves, committed in order: the player's available prefix is always contiguous. */
internal object DownloadRanges {
    suspend fun receive(context: android.content.Context,store: DownloadStore,id: String,url: String,headers: Map<String,String>,target: DownloadTransferFile,start: Long,total: Long,validator: String,connections: Int, limiter: DownloadChunkPacer, expectedResource: String? = null, partPreference: String = "1"): Boolean = coroutineScope {
        var position=start
        target.open().use { out ->
            out.setLength(start);out.seek(start)
            while(position<total) {
                ensureActive(); if(store.get(id)?.state!="DOWNLOADING")return@coroutineScope false
                val time=android.os.SystemClock.elapsedRealtime(); val beginning=position
                val ranges = downloadSegmentWave(beginning,total,connections,partPreference,limiter.rateLimited)
                val parts=ranges.map { range -> async(Dispatchers.IO) {
                    val offset=range.first
                    val end=range.last
                    val c=DownloadHttp.connect(url,headers,offset,validator,end,allowMediaHttpDowngrade=true,
                        redirectCookieProvider=DownloadSessionHeaders::cookieForTarget)
                    try {
                        val status=c.responseCode
                        if (status in setOf(401,403,404,410)) throw Refused(status)
                        if (status in setOf(408,425,429) || status>=500)
                            throw DownloadRetryableHttpFailure(status,c.getHeaderField("Retry-After"))
                        if (expectedResource!=null && c.url.toString()!=expectedResource)
                            throw IOException("Destino da faixa mudou")
                        val r=DownloadHttp.range(c.getHeaderField("Content-Range"))
                        if(status!=206 || r?.start!=offset || r.end!=end || r.total!=total || c.getHeaderField("ETag")!=validator)throw IOException("Servidor não confirmou as faixas paralelas")
                        if(c.getHeaderField("Content-Encoding")?.let {it!="identity"}==true)throw IOException("Representação comprimida")
                        val bytes=ByteArray((end-offset+1).toInt());var read=0
                        c.inputStream.use { input ->
                            while(read<bytes.size) {ensureActive();if(store.get(id)?.state!="DOWNLOADING")throw Paused();val n=input.read(bytes,read,limiter.readSize(bytes.size-read));if(n<0)throw IOException("Faixa incompleta");limiter.consume(n);read+=n}
                            if(input.read()!=-1)throw IOException("Faixa maior que o esperado")
                        };bytes
                    } finally {c.disconnect()}
                } }
                val values=parts.awaitAll()
                if(store.get(id)?.state!="DOWNLOADING")return@coroutineScope false
                values.forEach {out.write(it);position+=it.size};out.sync()
                store.mutate(id){it.put("bytes",position).put("speed",(position-beginning)*1000/(android.os.SystemClock.elapsedRealtime()-time).coerceAtLeast(1))}
                DownloadCaptureGuard.probe(context,store,id,target.readUri(),position)
            }
        }
        true
    }
    class Paused: IOException()
    class Refused(val status: Int): IOException()
}
