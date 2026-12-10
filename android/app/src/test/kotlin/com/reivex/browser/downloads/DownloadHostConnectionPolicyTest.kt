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

    @Test fun configuredSiteSharesCapacityAcrossRedirectsButNotAcrossProfiles() = runBlocking {
        val global = DownloadHostConnections(2)
        val firstProfile = DownloadHostConnections(1)
        val secondProfile = DownloadHostConnections(1)
        val source = "example.test"
        val one = DownloadSiteHostAdmission(global, firstProfile, source)
        val two = DownloadSiteHostAdmission(global, secondProfile, source)
        assertEquals(1, one.limit)

        val initial = one.acquire("origin-one.test") { true }
        val redirected = async { one.acquire("origin-two.test") { true } }
        withTimeout(2000) {
            two.acquire("origin-two.test") { true }.use {
                assertFalse(redirected.isCompleted)
                assertEquals(2, global.activeHosts)
            }
            initial.close()
            redirected.await().close()
        }
        assertEquals(0, global.activeHosts)
        assertEquals(0, firstProfile.activeHosts)
        assertEquals(0, secondProfile.activeHosts)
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
