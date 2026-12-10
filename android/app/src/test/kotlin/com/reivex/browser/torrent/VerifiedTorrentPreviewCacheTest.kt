package com.reivex.browser.torrent

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class VerifiedTorrentPreviewCacheTest {
    private fun fixture(name: Char): TorrentManifest {
        val info = "d6:lengthi1e4:name1:${name}12:piece lengthi16384e6:pieces20:01234567890123456789e"
        val id = TorrentIdentity("btih", MessageDigest.getInstance("SHA-1").digest(info.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        return TorrentManifest("unused", emptyList(), setOf(id), "unused", "d4:info${info}e".encodeToByteArray())
    }

    private fun public(fixture: TorrentManifest) = TorrentTrackerMetadata(fixture.identities, false, emptyList())

    @Test fun coldMissAndWarmHitDoNotInvokeTheVerifierOrOpenAnySession() {
        val fixture = fixture('a')
        var calls = 0
        val cache = VerifiedTorrentPreviewCache({ calls++; public(fixture) })
        assertNull(cache.find(fixture.identities, false))
        assertEquals(0, calls)
        assertTrue(cache.remember(fixture.identities, fixture, false))
        assertArrayEquals(fixture.verifiedV1PreviewDescriptor, cache.find(fixture.identities, false))
        assertEquals(1, calls)
        assertNull(cache.find(fixture('b').identities, false))
        assertEquals(1, calls)
    }

    @Test fun inFlightVerifiedParsingCannotReuseBytesAfterAnonymityTransition() {
        val fixture = fixture('a')
        val cache = VerifiedTorrentPreviewCache({ public(fixture) })
        assertTrue(cache.remember(fixture.identities, fixture, false))
        val inFlight = checkNotNull(cache.readSnapshot(fixture.identities, false))
        assertTrue(cache.isStillPublic(inFlight, false))
        // Switching anonymity on invalidates even a copied snapshot. Switching back off
        // and refilling the same key cannot make the earlier snapshot valid again.
        cache.invalidate()
        assertTrue(cache.remember(fixture.identities, fixture, false))
        assertFalse(cache.isStillPublic(inFlight, false))
        val newlyRead = checkNotNull(cache.readSnapshot(fixture.identities, false))
        assertFalse(cache.isStillPublic(newlyRead, true))
    }

    @Test fun copiesBothDirectionsAndExpiresWithoutSlidingTheTtl() {
        val fixture = fixture('a')
        var now = 0L
        val expected = requireNotNull(fixture.verifiedV1PreviewDescriptor).copyOf()
        val cache = VerifiedTorrentPreviewCache({ public(fixture) }, { now }, ttlMs = 100)
        assertTrue(cache.remember(fixture.identities, fixture, false))
        fixture.verifiedV1PreviewDescriptor.fill(0)
        now = 99L
        val loaded = requireNotNull(cache.find(fixture.identities, false))
        assertArrayEquals(expected, loaded)
        loaded.fill(0)
        assertArrayEquals(expected, cache.find(fixture.identities, false))
        now = 100L
        assertNull(cache.find(fixture.identities, false))
    }

    @Test fun refusesMismatchesHybridPrivateTrackersAndAnonymousAndDropsInvalidatedHits() {
        val fixture = fixture('a')
        var report = public(fixture)
        val cache = VerifiedTorrentPreviewCache({ report })
        assertFalse(cache.remember(fixture('b').identities, fixture, false))
        val hybrid = fixture.identities + TorrentIdentity("btmh", "d".repeat(64))
        assertFalse(cache.remember(hybrid, fixture.copy(identities = hybrid), false))
        assertFalse(cache.remember(fixture.identities,
            fixture.copy(verifiedV1PreviewDescriptor = fixture('b').verifiedV1PreviewDescriptor), false))
        assertFalse(cache.remember(fixture.identities, fixture.copy(verifiedV1PreviewDescriptor = null), false))
        report = report.copy(isPrivate = true)
        assertFalse(cache.remember(fixture.identities, fixture, false))
        report = report.copy(isPrivate = false, trackers = listOf("fixture"))
        assertFalse(cache.remember(fixture.identities, fixture, false))
        report = public(fixture)
        assertFalse(cache.remember(fixture.identities, fixture, true))
        assertTrue(cache.remember(fixture.identities, fixture, false))
        assertNull(cache.find(fixture.identities, true))
        assertNull(cache.find(fixture.identities, false))
        assertTrue(cache.remember(fixture.identities, fixture, false))
        cache.remove(fixture.identities)
        assertNull(cache.find(fixture.identities, false))
    }

    @Test fun byteAndEntryBudgetsEvictLeastRecentlyUsedAndRejectOversize() {
        val a = fixture('a')
        val b = fixture('b')
        val c = fixture('c')
        val byBytes = mapOf('a' to a, 'b' to b, 'c' to c)
        val len = requireNotNull(a.verifiedV1PreviewDescriptor).size
        for ((entries, bytes) in listOf(2 to len * 3, 3 to len * 2)) {
            var item = a
            val cache = VerifiedTorrentPreviewCache({ public(item) }, entryLimit = entries, byteLimit = bytes)
            fun add(key: Char) {
                item = byBytes.getValue(key)
                assertTrue(cache.remember(item.identities, item, false))
            }
            add('a')
            add('b')
            assertNotNull(cache.find(a.identities, false))
            add('c')
            assertNull(cache.find(b.identities, false))
            assertNotNull(cache.find(a.identities, false))
            assertNotNull(cache.find(c.identities, false))
        }
        assertFalse(VerifiedTorrentPreviewCache({ public(a) }, byteLimit = len - 1)
            .remember(a.identities, a, false))
    }

    @Test fun anAnonymousLookupInvalidatesAnInFlightWrite() {
        val fixture = fixture('a')
        lateinit var cache: VerifiedTorrentPreviewCache
        cache = VerifiedTorrentPreviewCache({
            assertNull(cache.find(fixture.identities, true))
            public(fixture)
        })
        assertFalse(cache.remember(fixture.identities, fixture, false))
        assertNull(cache.find(fixture.identities, false))
    }

    @Test fun failuresAreSafeMissesExceptCancellation() {
        val fixture = fixture('a')
        assertFalse(VerifiedTorrentPreviewCache({ throw UnsatisfiedLinkError() })
            .remember(fixture.identities, fixture, false))
        val cancelled = CancellationException()
        val cache = VerifiedTorrentPreviewCache({ throw cancelled })
        assertSame(cancelled, runCatching { cache.remember(fixture.identities, fixture, false) }.exceptionOrNull())
    }
}
