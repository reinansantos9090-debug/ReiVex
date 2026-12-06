package com.reivex.browser.downloads

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class DownloadHostConnectionPolicyTest {
    @Test fun disabledIsDefaultAndSettingsCanOnlyChooseKnownCaps() {
        assertEquals(0, parseDownloadHostConnectionLimit(null))
        assertEquals(0, parseDownloadHostConnectionLimit("17"))
        assertEquals(2, parseDownloadHostConnectionLimit("2"))
    }

    @Test fun aBusyHostDoesNotHoldAnotherHostAndClosingReleasesTheWaitingSlot() = runBlocking {
        val cap = DownloadHostConnections(1)
        val first = cap.acquire("EXAMPLE.test.") { true }
        val next = async { cap.acquire("example.test") { true } }
        withTimeout(2000) {
            cap.acquire("other.test") { true }.use { assertEquals(2, cap.activeHosts) }
            assertFalse(next.isCompleted)
            first.close()
            first.close()
            next.await().use { assertEquals(1, cap.activeHosts) }
        }
        assertEquals(0, cap.activeHosts)
    }

    @Test fun exactCapDoesNotAllocateSlotsForUnlistedHostsWhenDefaultIsUnlimited() = runBlocking {
        val cap = DownloadHostConnections(0, mapOf("xn--bcher-kva.test" to 1))
        cap.acquire("Bücher.test.") { true }.use {
            val waiting = async { cap.acquire("xn--bcher-kva.test") { true } }
            repeat(3) {
                cap.acquire("sub.xn--bcher-kva.test") { true }.use { assertEquals(1, cap.activeHosts) }
            }
            delay(25)
            assertFalse(waiting.isCompleted)
            waiting.cancelAndJoin()
        }
        assertEquals(0, cap.activeHosts)
    }

    @Test fun domainRulesCanTightenButNotRaiseTheGlobalFallback() = runBlocking {
        val cap = DownloadHostConnections(2, mapOf("tight.test" to 1, "generous.test" to 16))
        cap.acquire("tight.test") { true }.use {
            cap.acquire("generous.test") { true }.use {
                cap.acquire("generous.test") { true }.use {
                    val onTight = async { cap.acquire("tight.test") { true } }
                    val onGenerous = async { cap.acquire("generous.test") { true } }
                    delay(25)
                    assertFalse(onTight.isCompleted)
                    assertFalse(onGenerous.isCompleted)
                    onTight.cancelAndJoin()
                    onGenerous.cancelAndJoin()
                }
            }
        }
        assertEquals(0, cap.activeHosts)
    }

    @Test fun cancelledAndPausedWaitersCannotKeepSlotsOrLeakHostEntries() = runBlocking {
        val cap = DownloadHostConnections(1)
        cap.acquire("example.test") { true }.use {
            val cancelled = async { cap.acquire("example.test") { true } }
            delay(25)
            cancelled.cancelAndJoin()
            assertEquals(1, cap.activeHosts)
            var active = true
            val paused = async { runCatching { cap.acquire("example.test") { active } } }
            delay(25)
            active = false
            assertTrue(withTimeout(1500) { paused.await().exceptionOrNull() } is DownloadHostWaitStopped)
        }
        assertEquals(0, cap.activeHosts)
    }
}
