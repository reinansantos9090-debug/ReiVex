package com.reivex.browser.torrent

import java.io.IOException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorrentPreviewDhtStartupTest {
    private val v1 = "xt=urn:btih:" + "a".repeat(40)
    private val v2 = "xt=urn:btmh:1220" + "b".repeat(64)
    private fun magnet(query: String) = checkNotNull(torrentMagnetInput("magnet:?" + query))

    @Test fun waitsOnlyForNonAnonymousTrackerlessV1PreviewWithDhtEnabled() {
        val defaults = TorrentOptions()
        assertTrue(defaults.waitForDhtBeforeTrackerlessPreview(magnet(v1)))
        assertTrue(defaults.waitForDhtBeforeTrackerlessPreview(magnet(v1 + "&dn=local")))
        assertFalse(defaults.waitForDhtBeforeTrackerlessPreview(magnet(v1 + "&tr=https%3A%2F%2Ftracker.example.org%2Fannounce")))
        assertFalse(defaults.waitForDhtBeforeTrackerlessPreview(magnet(v1 + "&" + v2)))
        assertFalse(defaults.waitForDhtBeforeTrackerlessPreview(magnet(v2)))
        assertFalse(defaults.copy(anonymous = true).waitForDhtBeforeTrackerlessPreview(magnet(v1)))
        assertFalse(defaults.copy(dht = false).waitForDhtBeforeTrackerlessPreview(magnet(v1)))
    }

    @Test fun leavesNativeAliasAndHintInputsOnTheExistingPath() {
        val defaults = TorrentOptions()
        assertFalse(defaults.waitForDhtBeforeTrackerlessPreview(magnet(v1 + "&tr.1=placeholder")))
        assertFalse(defaults.waitForDhtBeforeTrackerlessPreview(magnet(v1 + "&xt.1=placeholder")))
        assertFalse(defaults.waitForDhtBeforeTrackerlessPreview(magnet(v1 + "&custom=placeholder")))
    }

    @Test fun waitsForLateDhtAndResumesTheSameHandleOnlyOnce() = runBlocking {
        var checks = 0
        var resumes = 0
        var waits = 0
        var notices = 0
        resumeTorrentPreview(
            awaitDhtStartup = true, isDhtRunning = { ++checks == 3 },
            checkAllowed = {},
            wait = { assertEquals(0, resumes); waits++ },
            onWaiting = { notices++ }, resume = { resumes++ },
        )
        assertEquals(listOf(3, 1, 2, 1), listOf(checks, resumes, waits, notices))
    }

    @Test fun immediatelyResumesWhenReadyAndNeverQueriesDhtForExcludedInputs() = runBlocking {
        var resumes = 0
        resumeTorrentPreview(true, { true }, {}, { error("waited for running DHT") }, { error("reported wait") }, { resumes++ })
        resumeTorrentPreview(false, { error("queried DHT for an excluded input") }, {}, { error("waited") },
            { error("reported wait") }, { resumes++ })
        assertEquals(2, resumes)
    }

    @Test fun neverResumesAfterLossOfPolicyDuringReadinessProbe() = runBlocking {
        var allowed = true
        val failure = runCatching {
            resumeTorrentPreview(
                true, { allowed = false; true },
                { if (!allowed) throw IOException("policy denied") },
                { error("waited for running DHT") }, {}, { error("resumed without policy") },
            )
        }.exceptionOrNull()
        assertTrue(failure is IOException)
    }

    @Test fun neverResumesAfterCancellationAtLastPolicyCheck() = runBlocking {
        var checks = 0
        var resumed = false
        val task = launch {
            resumeTorrentPreview(
                true, { true }, { if (++checks == 2) cancel() },
                { error("waited for running DHT") }, {}, { resumed = true },
            )
        }
        task.join()
        assertTrue(task.isCancelled)
        assertFalse(resumed)
        assertEquals(2, checks)
    }

    @Test fun callerTimeoutNeverResumesWhenDhtDoesNotStart() = runBlocking {
        var resumed = false
        assertNull(withTimeoutOrNull(100L) {
            resumeTorrentPreview(true, { false }, {}, { delay(Long.MAX_VALUE) }, {}, { resumed = true })
        })
        assertFalse(resumed)
    }
}
