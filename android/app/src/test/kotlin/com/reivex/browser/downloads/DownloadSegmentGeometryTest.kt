package com.reivex.browser.downloads

import org.junit.Assert.*
import org.junit.Test

class DownloadSegmentGeometryTest {
    private val mib = 1024L * 1024
    @Test fun largerPartsReduceRequestsButKeepTheSameRepresentation() {
        fun count(preference: String): Int {
            var start=0L
            var count=0
            while (start < 32*mib) {
                val wave=downloadSegmentWave(start,32*mib,4,preference)
                assertEquals(start,wave.first().first)
                assertTrue(wave.zipWithNext().all { (a,b) -> a.last + 1 == b.first })
                count+=wave.size
                start=wave.last().last+1
            }
            assertEquals(32*mib,start)
            return count
        }
        assertEquals(32,count("1"))
        assertEquals(16,count("2"))
        assertEquals(8,count("4"))
    }

    @Test fun optInTailSpreadsRemainingBytesWithoutChangingOffsetsOrExceedingLimits() {
        val start = Long.MAX_VALUE - 3 * mib - 17
        val total = Long.MAX_VALUE
        val original = downloadSegmentWave(start, total, 4, "4")
        assertEquals(1, original.size)
        val balanced = downloadSegmentWave(start, total, 4, "4", balanceTail = true)
        assertEquals(4, balanced.size)
        assertEquals(start, balanced.first().first)
        assertEquals(total - 1, balanced.last().last)
        assertTrue(balanced.zipWithNext().all { (a, b) -> a.last + 1 == b.first })
        val lengths = balanced.map { it.last - it.first + 1 }
        assertEquals(3 * mib + 17, lengths.sum())
        assertTrue(lengths.max() - lengths.min() <= 1L)
        assertTrue(lengths.min() >= 512L * 1024)
    }

    @Test fun balancingLeavesRateLimitedTransfersAndOrdinaryFullWavesUnchanged() {
        assertEquals(downloadSegmentWave(0, 3 * mib, 4, "4", rateLimited = true),
            downloadSegmentWave(0, 3 * mib, 4, "4", rateLimited = true, balanceTail = true))
        assertEquals(downloadSegmentWave(0, 64 * mib, 4, "4"),
            downloadSegmentWave(0, 64 * mib, 4, "4", balanceTail = true))
        assertEquals(downloadSegmentWave(0, 512 * 1024L, 4, "4"),
            downloadSegmentWave(0, 512 * 1024L, 4, "4", balanceTail = true))
    }

    @Test fun explicitPartMinimumReducesWorkersBeforeExhaustingWaveBudget() {
        val wave = downloadSegmentWave(0, 128*mib, 32, "1", minimumPartBytes = 4*mib)
        assertEquals(4, wave.size)
        assertEquals(List(4) { 4*mib }, wave.map { it.last - it.first + 1 })
        assertEquals(16*mib - 1, wave.last().last)
        assertEquals(4, downloadHttpPartWorkerCeiling(32, 4*mib, rateLimited = false))
        assertEquals(16, downloadHttpPartWorkerCeiling(32, 4*mib, rateLimited = true))
    }

    @Test fun explicitPartMinimumKeepsTailContiguousWithoutTinyBalancedParts() {
        val wave = downloadSegmentWave(0, 9*mib, 32, "1", balanceTail = true, minimumPartBytes = 4*mib)
        assertEquals(listOf(0L until 4*mib, 4*mib until 8*mib, 8*mib until 9*mib), wave)
        assertEquals(0L, downloadHttpMinPartBytes("999"))
        assertEquals(512*1024L, downloadHttpMinPartBytes("512"))
    }

    @Test fun capsWaveMemoryAndCoercesUnknownPreferencesToDefault() {
        for (connections in 1..32) {
            val wave=downloadSegmentWave(0,128*mib,connections,"4")
            assertEquals(connections,wave.size)
            assertTrue(wave.all { it.last >= it.first })
            assertTrue(wave.sumOf { it.last - it.first + 1 } <= 16*mib)
        }
        val thirtyTwo = downloadSegmentWave(0,128*mib,32,"4")
        assertEquals(512*1024L, thirtyTwo.first().last - thirtyTwo.first().first + 1)
        val defaults = downloadSegmentWave(0,32*mib,4,"1")
        assertEquals(defaults, downloadSegmentWave(0,32*mib,4,"999"))
        assertEquals(defaults, downloadSegmentWave(0,32*mib,4,"4",rateLimited = true))
        assertEquals(listOf((Long.MAX_VALUE-10)..(Long.MAX_VALUE-1)),
            downloadSegmentWave(Long.MAX_VALUE-10,Long.MAX_VALUE,16,"4"))
    }
}
