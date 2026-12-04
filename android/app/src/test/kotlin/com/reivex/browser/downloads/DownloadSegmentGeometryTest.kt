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
