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

    @Test fun rollingRangeMatchesTheFirstUnbalancedWaveRange() {
        val bounds = listOf(
            -1L to 32 * mib,
            0L to 0L,
            8 * mib to 8 * mib,
            8 * mib + 1L to 8 * mib,
            0L to 128 * mib,
            5 * mib + 17L to 128 * mib,
            32 * mib - 3L * mib - 17L to 32 * mib,
            32 * mib - 1L to 32 * mib,
            0L to Long.MAX_VALUE,
            Long.MAX_VALUE - 10L to Long.MAX_VALUE,
        )
        for (connections in listOf(Int.MIN_VALUE) + (0..33) + Int.MAX_VALUE) {
            for (preference in listOf("1", "2", "4", "999")) {
                for (rateLimited in listOf(false, true)) {
                    for ((start, total) in bounds) {
                        assertEquals(
                            "start=$start total=$total connections=$connections preference=$preference limited=$rateLimited",
                            downloadSegmentWave(start, total, connections, preference, rateLimited).firstOrNull(),
                            downloadRollingSegmentRange(start, total, connections, preference, rateLimited),
                        )
                    }
                }
            }
        }
    }
}
