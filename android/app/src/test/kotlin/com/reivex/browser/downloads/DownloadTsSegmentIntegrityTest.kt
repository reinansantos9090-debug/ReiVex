package com.reivex.browser.downloads

import java.io.IOException
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadTsSegmentIntegrityTest {
    private fun packet(counter:Int):ByteArray=ByteArray(188){0xff.toByte()}.apply {
        this[0]=0x47
        this[1]=0x01 // PID 256
        this[2]=0x00
        this[3]=(0x10 or (counter and 15)).toByte()
    }

    @Test fun acceptsUnalignedNetworkReadsAndContinuousSegments() {
        val guard=DownloadTsSegmentIntegrity()
        val first=packet(0)+packet(1)
        guard.accept(first,0,113)
        guard.accept(first,113,first.size-113)
        guard.finishSegment()
        val next=packet(2)
        guard.accept(next,0,next.size)
        guard.finishSegment()
    }

    @Test fun toleratesContinuityJumpsDuplicatesAndTei() {
        // Real HLS segmenters reset/skip continuity counters and mark
        // damaged packets with TEI; players conceal both, so the guard
        // resyncs instead of refusing valid TS bytes.
        val guard=DownloadTsSegmentIntegrity()
        guard.accept(packet(0),0,188)
        guard.finishSegment()
        val skipped=packet(2)
        guard.accept(skipped,0,skipped.size)
        guard.accept(skipped,0,skipped.size) // duplicate counter
        val tei=packet(3).apply { this[1]=0x81.toByte() }
        guard.accept(tei,0,tei.size)
        guard.finishSegment()
    }

    @Test fun byteRangeMayEndMidPacket() {
        val guard=DownloadTsSegmentIntegrity()
        val bytes=packet(0)+packet(1)
        guard.accept(bytes,0,200)
        guard.finishSegment(allowPartialPacket=true)
        guard.accept(bytes,200,bytes.size-200)
        guard.finishSegment(allowPartialPacket=true)
    }

    @Test fun rejectsCorruptOrTruncatedSegments() {
        val malformed=packet(0).apply { this[3]=0xd0.toByte() } // scrambled, no payload control
        val guard=DownloadTsSegmentIntegrity()
        assertThrows(IOException::class.java) {
            guard.accept(malformed,0,malformed.size)
        }
        val incomplete=DownloadTsSegmentIntegrity()
        incomplete.accept(packet(0),0,120)
        assertThrows(IOException::class.java) { incomplete.finishSegment() }
    }
}
