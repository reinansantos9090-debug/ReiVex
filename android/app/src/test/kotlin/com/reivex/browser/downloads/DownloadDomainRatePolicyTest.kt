package com.reivex.browser.downloads

import java.util.concurrent.ConcurrentHashMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadDomainRatePolicyTest {
    @Test fun activeTransferAppliesALiveCapToAnAlreadyIssuedPacer() {
        val clock = { 100L }
        val global = DownloadGlobalLimiter(clock)
        val factory = DownloadDomainRatePacerFactory(
            global, 0, emptyMap(), java.util.concurrent.ConcurrentHashMap(), clock, liveItemRate = true,
        )
        val pacer = factory.forHost("example.test")
        assertEquals(262144, pacer.readSize(262144))
        factory.updateItemRate(256)
        assertEquals(65536, pacer.readSize(262144))
        factory.updateItemRate(0)
        assertEquals(262144, pacer.readSize(262144))
    }

    @Test fun twoItemsShareQueueRateWhileOtherQueuesRemainIndependent() {
        val elapsed = { 1000L }
        val global = DownloadGlobalLimiter(elapsed)
        val sharedQueue = DownloadGlobalLimiter(elapsed).apply { setLimit(256L * 1024) }
        val otherQueue = DownloadGlobalLimiter(elapsed).apply { setLimit(256L * 1024) }
        fun pacer(queue: DownloadGlobalLimiter) = DownloadDomainRatePacerFactory(
            global, 0, emptyMap(), java.util.concurrent.ConcurrentHashMap(), elapsed, queue,
        ).forHost("example.org") as DownloadCombinedPacer
        val first = pacer(sharedQueue)
        val second = pacer(sharedQueue)
        val separate = pacer(otherQueue)
        assertEquals(125L, first.remaining(first.reserve(32 * 1024)))
        val secondSlot = second.reserve(32 * 1024)
        assertEquals(250L, second.remaining(secondSlot))
        assertEquals(125L, separate.remaining(separate.reserve(32 * 1024)))
        sharedQueue.setLimit(0)
        assertEquals(0L, second.remaining(secondSlot))
    }

    @Test fun rulesAreCanonicalExactHostsAndRoundTripInSmallLocalFormat() {
        val rules = mapOf("EXAMPLE.com." to 128, "münich.example" to 512)
        val encoded = DownloadDomainRatePolicy.encode(rules)
        assertEquals("example.com=128\nxn--mnich-kva.example=512", encoded)
        assertEquals(mapOf("example.com" to 128, "xn--mnich-kva.example" to 512), DownloadDomainRatePolicy.parse(encoded))
        val parsed = DownloadDomainRatePolicy.parse(encoded)!!
        assertEquals(128, DownloadDomainRatePolicy.rateKiBForHost("Example.COM", parsed))
        assertEquals(null, DownloadDomainRatePolicy.rateKiBForHost("cdn.example.com", parsed))
        assertEquals(null, DownloadDomainRatePolicy.rateKiBForHost("example.com.evil", parsed))
    }

    @Test fun rejectsUrlsWildcardsPortsDuplicatesAndOutOfRangeValues() {
        listOf("https://example.com", "example.com/path", "user@example.com", "*.example.com", "example.com:443", "bad..example").forEach {
            assertEquals(null, DownloadDomainRatePolicy.canonicalHost(it))
        }
        assertEquals(null, DownloadDomainRatePolicy.parse("example.com=128\nEXAMPLE.com.=256"))
        assertEquals(null, DownloadDomainRatePolicy.parse("example.com=999"))
        assertEquals(null, DownloadDomainRatePolicy.parse("example.com=64\n*.example.com=128"))
        assertEquals(null, DownloadDomainRatePolicy.parse("x".repeat(DownloadDomainRatePolicy.MAX_ENCODED_CHARS + 1)))
        assertEquals(null, DownloadDomainRatePolicy.encode(mapOf("example.com" to 1)))
        val maximum = (1..DownloadDomainRatePolicy.MAX_RULES).associate { "h$it.example" to 64 }
        assertEquals(DownloadDomainRatePolicy.MAX_RULES, DownloadDomainRatePolicy.parse(DownloadDomainRatePolicy.encode(maximum))?.size)
        assertNull(DownloadDomainRatePolicy.encode((1..(DownloadDomainRatePolicy.MAX_RULES + 1)).associate { "h$it.example" to 64 }))
    }

    @Test fun hostRateIsAnAdditionalSharedCeilingAndUnmatchedHostsKeepExistingPacer() {
        var now = 0L
        val clock = { now }
        val global = DownloadGlobalLimiter(clock).apply { setLimit(512L * 1024) }
        val sharedDomains = ConcurrentHashMap<String, DownloadGlobalLimiter>()
        val rule = mapOf("download.example" to 128)
        val first = DownloadDomainRatePacerFactory(global, 256, rule, sharedDomains, clock)
        val second = DownloadDomainRatePacerFactory(global, 0, rule, sharedDomains, clock)
        val firstHost = first.forHost("download.example") as DownloadCombinedPacer
        val secondHost = second.forHost("DOWNLOAD.EXAMPLE.") as DownloadCombinedPacer
        val reservationA = firstHost.reserve(64 * 1024)
        val reservationB = secondHost.reserve(64 * 1024)
        assertEquals(500L, firstHost.remaining(reservationA)) // 128 KiB/s is stricter than global/item.
        assertEquals(1000L, secondHost.remaining(reservationB)) // Same host timeline shared across downloads.
        assertSame(global, second.forHost("another.example"))
        assertTrue(firstHost.rateLimited)
        assertEquals(64 * 1024, firstHost.readSize(256 * 1024))

        val stricterGlobal = DownloadGlobalLimiter(clock).apply { setLimit(64L * 1024) }
        val higherHostRule = DownloadDomainRatePacerFactory(
            stricterGlobal, 0, mapOf("download.example" to 512), ConcurrentHashMap(), clock,
        ).forHost("download.example") as DownloadCombinedPacer
        assertEquals(1000L, higherHostRule.remaining(higherHostRule.reserve(64 * 1024)))
    }

    @Test fun allExactCapsInRedirectChainRemainAppliedToTheBody() {
        val clock = { 0L }
        val global = DownloadGlobalLimiter(clock)
        val registry = ConcurrentHashMap<String, DownloadGlobalLimiter>()
        val factory = DownloadDomainRatePacerFactory(global, 0,
            mapOf("source.example" to 128, "redirect.example" to 64), registry, clock)
        val chainPacer = factory.forHosts(listOf("source.example", "redirect.example")) as DownloadCombinedPacer
        assertEquals(1000L, chainPacer.remaining(chainPacer.reserve(64 * 1024)))
        val source = factory.forHost("source.example") as DownloadCombinedPacer
        val redirect = factory.forHost("redirect.example") as DownloadCombinedPacer
        assertEquals(1000L, source.remaining(source.reserve(64 * 1024)))
        assertEquals(2000L, redirect.remaining(redirect.reserve(64 * 1024)))
    }
    @Test fun preferencesChangeOnlyBetweenBatchesAndDontReleaseOlderReservations() {
        val clock = { 0L }
        val global = DownloadGlobalLimiter(clock)
        val active = DownloadDomainRateBatch("files.example=64")
        fun pacer(batch: DownloadDomainRateBatch) = DownloadDomainRatePacerFactory(
            global, 0, batch.rules, batch.limiters, clock,
        ).forHost("files.example")

        val first = pacer(active) as DownloadCombinedPacer
        val slot = first.reserve(64 * 1024)
        val overlapping = pacer(active) as DownloadCombinedPacer
        assertEquals(2000L, overlapping.remaining(overlapping.reserve(64 * 1024)))
        assertSame(active, active.atIdle("FILES.example=64"))
        val next = active.atIdle("files.example=128")
        val nextPacer = pacer(next) as DownloadCombinedPacer
        assertEquals(500L, nextPacer.remaining(nextPacer.reserve(64 * 1024)))
        assertEquals(1000L, first.remaining(slot))
        assertSame(global, pacer(next.atIdle("")))
    }
}
