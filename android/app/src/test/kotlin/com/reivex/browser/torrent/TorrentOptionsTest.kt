package com.reivex.browser.torrent

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TorrentOptionsTest {
    @Test fun missingOrUnreadableSettingsPreserveLegacyRatesAndDoNotOptInToUploadOrDiskAutomation() {
        val old = TorrentOptions(maxDownloadKiB = 4096, maxUploadKiB = 128, dht = false)
        assertEquals(old, TorrentOptions.decode(null, old))
        assertEquals(old, TorrentOptions.decode("{", old))
        assertFalse(old.seeding)
        assertFalse(old.mayWatch)
        assertFalse(old.removeImported)
        assertFalse(old.sequentialDownload)
        assertFalse(old.usesSequentialTransfer(isSeed = false))
    }

    @Test fun optionsRoundTripWithIndependentNetworkAndStorageControls() {
        val options = TorrentOptions(maxDownloadKiB = 300, dht = false, downloading = false,
            defaultTrackers = listOf("udp://tracker.example:443/announce"), seeding = true,
            simultaneousSeeds = 9, seedUploadKiB = 0, seedRatioPercent = 125, seedMinutes = 35,
            separateStorage = true, catalog = false, outputTree = "content://test/tree/output",
            autoAdd = true, removeImported = true, watchTree = "content://test/tree/watch",
            globalConnections = 210, perTorrentConnections = 70, uploadSlots = 4,
            lsd = true, utp = false, upnp = true, natPmp = true, incoming = false, anonymous = true,
            encryption = TorrentEncryption.REQUIRE, encryptIncoming = false, encryptOutgoing = true,
            randomPort = false, portStart = 37000, portEnd = 37010, sequentialDownload = true)
        assertEquals(options, TorrentOptions.decode(options.encode()))
        assertFalse(options.mayDownload)
        assertFalse(options.mayWatch)
        assertTrue(options.allowsSeeding(0, 1, 10))
        assertTrue(options.usesSequentialTransfer(isSeed = false))
        assertFalse(options.usesSequentialTransfer(isSeed = true))
        assertEquals(37000, options.listenPort)
        assertEquals(10, options.portRetries)
    }

    @Test fun capsInvalidPortsAndAggregateConnections() {
        val options = TorrentOptions.decode("""{"portStart":65530,"portEnd":23,"randomPort":false,"globalConnections":4,"torrentConnections":75}""")
        assertEquals(65530, options.listenPort)
        assertEquals(0, options.portRetries)
        assertEquals(10, options.effectivePerTorrentConnections)
        assertFalse(TorrentOptions.decode("""{"download":1}""").sequentialDownload)
    }

    @Test fun seedStopsAtEitherLimitAndWatchNeedsTheOptInAndATree() {
        val options = TorrentOptions(seeding = true, seedMinutes = 20, seedRatioPercent = 150, autoAdd = true)
        assertTrue(options.allowsSeeding(1499, 1199, 1000))
        assertFalse(options.allowsSeeding(1500, 1199, 1000))
        assertFalse(options.allowsSeeding(1000, 1200, 1000))
        assertFalse(options.copy(enabled = false).allowsSeeding(0, 0, 1000))
        assertFalse(options.mayWatch)
        assertTrue(options.copy(watchTree = "content://test/tree/watch").mayWatch)
    }

    @Test fun trackersAreStoredAsUniqueValidatedUrls() {
        assertEquals(listOf("https://tracker.example/announce"),
            defaultTorrentTrackers(" https://tracker.example/announce\nhttps://tracker.example/announce \n"))
        assertNull(defaultTorrentTrackers("file:///secret"))
        assertNull(defaultTorrentTrackers("https://alice:pass@tracker.example/announce"))
        assertNull(defaultTorrentTrackers((1..21).joinToString("\n") { "https://tracker$it.example/announce" }))
    }
}
