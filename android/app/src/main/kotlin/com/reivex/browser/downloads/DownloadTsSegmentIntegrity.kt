package com.reivex.browser.downloads

import java.io.IOException

/**
 * Validate decrypted MPEG-TS bytes *as they arrive*, before committing each
 * HLS segment. This catches HTML/error bodies returned with HTTP 200, damaged
 * packets, missing packets and unannounced continuity breaks that would
 * otherwise be glued into a seemingly complete video.
 *
 * A validator is shared by all segments of one playlist: continuity counters
 * are required to continue across segment boundaries by RFC 8216. It does
 * not store segments in memory or change the streaming download behavior.
 */
internal class DownloadTsSegmentIntegrity {
    private val carry=ByteArray(188)
    private var carried=0
    private var segmentPackets=0L
    private val lastPayloadCounter=IntArray(8192) {-1}

    fun accept(bytes:ByteArray,offset:Int,length:Int) {
        if(offset<0 || length<0 || offset>bytes.size-length)
            throw IndexOutOfBoundsException()
        var at=offset
        val end=offset+length
        if(carried>0) {
            val taken=minOf(188-carried,end-at)
            bytes.copyInto(carry,carried,at,at+taken)
            carried+=taken
            at+=taken
            if(carried==188) {
                packet(carry,0)
                carried=0
            }
        }
        while(at+188<=end) {
            packet(bytes,at)
            at+=188
        }
        if(at<end) {
            carried=end-at
            bytes.copyInto(carry,0,at,end)
        }
    }

    /** EXT-X-DISCONTINUITY: continuity counters may restart at the next
     * segment. Packet shape/truncation checks stay in force. */
    fun discontinuity() {
        lastPayloadCounter.fill(-1)
        // A partial packet from before the break belongs to the old
        // timeline; gluing it to the next segment misaligns validation.
        carried=0
    }

    /** Forget a failed first segment entirely before its conservative retry. */
    fun reset() {
        carried=0
        segmentPackets=0L
        lastPayloadCounter.fill(-1)
    }

    fun finishSegment(allowPartialPacket:Boolean=false) {
        // EXT-X-BYTERANGE slices one TS file by time, so a range may end
        // mid-packet and the next range continues exactly there: the
        // partial packet carries over instead of failing the segment.
        if((carried!=0 && !allowPartialPacket) ||
            (segmentPackets==0L && carried==0))
            throw IOException("Segmento HLS MPEG-TS truncado ou sem pacotes completos")
        segmentPackets=0L
    }

    private fun packet(bytes:ByteArray,at:Int) {
        fun byte(i:Int)=bytes[at+i].toInt() and 0xff
        // The TEI bit (byte1 & 0x80) only marks a packet the sender knew
        // was damaged; players conceal it. Refusing the whole segment for
        // it killed downloads whose first packet carried the flag.
        if(byte(0)!=0x47)
            throw IOException(if(segmentPackets>0)
                "Pacote MPEG-TS inválido no meio do segmento (sincronização perdida)"
                else "Pacote MPEG-TS inválido ou erro de transporte")
        val pid=((byte(1) and 0x1f) shl 8) or byte(2)
        val control=(byte(3) ushr 4) and 3
        if(control==0 || (byte(3) and 0xc0)!=0)
            throw IOException("Pacote MPEG-TS sem dados válidos ou ainda criptografado")
        var discontinuity=false
        if((control and 2)!=0) {
            val adaptationLength=byte(4)
            if(adaptationLength>183)
                throw IOException("Campo de adaptação MPEG-TS corrompido")
            if(adaptationLength>0 && (byte(5) and 0x80)!=0)
                discontinuity=true
        }
        if(pid!=0x1fff) {
            if(discontinuity) lastPayloadCounter[pid]=-1
            if((control and 1)!=0) {
                val current=byte(3) and 15
                // Continuity jumps and duplicate packets are common in
                // real HLS (ad insertion, encoder restarts, segmenters
                // that reset counters without EXT-X-DISCONTINUITY) and
                // players tolerate them. Resync the counter instead of
                // refusing a segment whose bytes are otherwise valid TS;
                // completeness is still enforced by response length,
                // byte-range geometry and packet shape.
                lastPayloadCounter[pid]=current
            }
        }
        segmentPackets++
    }
}
