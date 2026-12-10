package com.reivex.browser.downloads

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedDownloadCompletionPolicyTest {
    @Test fun anotherUnfinishedEngineDefersAndNewestRealSuccessCanConsume() {
        val policy = CombinedDownloadCompletionPolicy()
        policy.started()
        assertFalse(policy.consumeIfIdle { false }) // One of the queues is paused/awaiting.
        assertTrue(policy.consumeIfIdle { true }) // Final committed success.
        assertFalse(policy.consumeIfIdle { true })
        policy.started()
        assertTrue(policy.consumeIfIdle { true }) // A genuinely new wave.
    }

    @Test fun simultaneousCompletionCallbacksClaimOnlyOnce() {
        val policy = CombinedDownloadCompletionPolicy()
        val start = CountDownLatch(1)
        val claimed = AtomicInteger()
        policy.started()
        val threads = List(12) {
            thread {
                start.await()
                if (policy.consumeIfIdle { true }) claimed.incrementAndGet()
            }
        }
        start.countDown()
        threads.forEach(Thread::join)
        assertEquals(1, claimed.get())
    }

    @Test fun noHistoryReplayAcrossPolicyInstance() {
        val old = CombinedDownloadCompletionPolicy()
        old.started()
        val freshProcess = CombinedDownloadCompletionPolicy()
        assertFalse(freshProcess.consumeIfIdle { true })
        assertTrue(old.consumeIfIdle { true })
    }

    @Test fun unknownStatesBlockAndSementingDoesNotRepresentTorrentWork() {
        assertTrue(httpStateBlocksCombinedCompletion("WAITING"))
        assertTrue(httpStateBlocksCombinedCompletion("PAUSED"))
        assertTrue(httpStateBlocksCombinedCompletion("unknown future state"))
        assertFalse(httpStateBlocksCombinedCompletion("COMPLETE"))
        assertTrue(torrentStateBlocksCombinedCompletion("QUEUED"))
        assertTrue(torrentStateBlocksCombinedCompletion("PAUSED"))
        assertTrue(torrentStateBlocksCombinedCompletion(""))
        assertFalse(torrentStateBlocksCombinedCompletion("READY"))
        assertFalse(torrentStateBlocksCombinedCompletion("SAVED"))
    }
}
