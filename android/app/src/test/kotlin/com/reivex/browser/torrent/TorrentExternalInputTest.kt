package com.reivex.browser.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TorrentExternalInputTest {
    private val hash = "0123456789abcdef0123456789abcdef01234567"

    @Test fun exactMagnetPreservesEscapedTrackersAndNames() {
        val query = "?xt=urn:btih:$hash&dn=My%20own%20files&tr=udp%3A%2F%2Ftracker.example%3A80%2Fannounce"
        assertEquals("magnet:$query", reviewableTorrentMagnet("MAGNET:$query", false))
    }

    @Test fun exactManualHashesUseExistingMagnetValidation() {
        assertNull(reviewableTorrentMagnet(hash, false))
        assertEquals("magnet:?xt=urn:btih:$hash", reviewableTorrentMagnet(hash.uppercase(), true))
        assertNotNull(reviewableTorrentMagnet("A".repeat(32), true))
        assertNotNull(reviewableTorrentMagnet("urn:btmh:1220" + "3".repeat(64), true))
        assertNull(reviewableTorrentMagnet("3".repeat(64), true))
    }

    @Test fun neverGuessesTorrentFromHttpOrUnrelatedText() {
        listOf(
            "http://127.0.0.1:12345/play?hash=$hash",
            "https://example.test/video/$hash",
            "texto $hash",
            "magnet:?xt=urn:btih:$hash\n",
            "magnet:?xt=urn:btih:$hash&so=1",
            "magnet:?xt=urn:btih:$hash&tr=file%3A%2F%2F%2Fexample",
            "torrent://invalid?index=1",
        ).forEach { assertNull(reviewableTorrentMagnet(it, true)) }
    }

    @Test fun nuvioIndexIsBoundToExactHashAndNotGuessedFromHttp() {
        val magnet = "magnet:?xt=urn:btih:$hash"
        assertEquals(IndexedTorrentReference(magnet, 3), nuvioTorrentReference("torrent://$hash?index=3"))
        assertEquals(IndexedTorrentReference(magnet, 0), nuvioTorrentReference("torrent://$hash/0"))
        assertEquals(IndexedTorrentReference(magnet, null), nuvioTorrentReference("torrent://$hash"))
        val v2 = "a5".repeat(32)
        assertEquals(IndexedTorrentReference("magnet:?xt=urn:btmh:1220$v2", 3),
            nuvioTorrentReference("torrent://$v2?index=3"))
        listOf("torrent://$hash?index=-1", "torrent://$hash?index=10000",
            "torrent://$hash/3?index=3", "torrent://$hash?index=3&index=4",
            "torrent://$hash?index=3&tr=udp://private.example", "torrent://user@$hash?index=3",
            "torrent://$hash?index=%33", "torrent://$hash:123?index=3",
            "http://127.0.0.1:8888/stream?link=$hash&index=3").forEach { assertNull(nuvioTorrentReference(it)) }
    }

    @Test fun incomingIndexMatchesNativeFileIndexAndNeverSubstitutesAnUnrelatedFile() {
        val files = listOf(TorrentMember("empty", 0, index = 1), TorrentMember("also.bin", 3, index = 7),
            TorrentMember("chosen.bin", 5, index = 8))
        assertEquals(listOf(files[2]), incomingTorrentMembers(files, 8))
        assertEquals(emptyList<TorrentMember>(), incomingTorrentMembers(files, 1))
        assertEquals(emptyList<TorrentMember>(), incomingTorrentMembers(files, 6))
        assertEquals(emptyList<TorrentMember>(), incomingTorrentMembers(files + files[2], 8))
    }

    @Test fun floatingLookupKeepsOnlyCompatibleTrackersAndASafeNameHint() {
        val raw = "magnet:?xt=urn:btih:$hash&dn=My%20video%0A&tr=udp%3A%2F%2Ftracker.example.org%3A80%2Fannounce" +
            "&tr=https%3A%2F%2Fprivate.example.org%2Fannounce%3Fpasskey%3Dsensitive" +
            "&tr=http%3A%2F%2F127.0.0.1%2Fannounce"
        val reference = checkNotNull(handoffTorrentReference(IndexedTorrentReference(raw, 8)))
        assertEquals("My video", reference.nameHint)
        assertEquals(listOf("tracker.example.org"), reference.trackerHosts)
        assertEquals("magnet:?xt=urn:btih:$hash", reference.identityMagnet)
        assertEquals(8, reference.memberIndex)
        assertEquals(listOf("udp://tracker.example.org:80/announce"), torrentMagnetInput(reference.magnet)?.trackers)
    }

    @Test fun floatingFlowDoesNotReplaceMissingOrUnusableIndices() {
        val good = TorrentMember("video.mp4", 42, index = 7)
        val zero = TorrentMember("empty.txt", 0, index = 2)
        val symlink = TorrentMember("link", 5, symbolicLink = true, index = 6)
        val manifest = TorrentManifest("title", listOf(zero, symlink, good), emptySet(), "")
        assertEquals(listOf(good), handoffTorrentMembers(manifest, 7))
        assertEquals(listOf(good), handoffTorrentMembers(manifest, null))
        listOf(0, 2, 6, 10).forEach { assertEquals(emptyList<TorrentMember>(), handoffTorrentMembers(manifest, it)) }
        assertEquals(emptyList<TorrentMember>(), handoffTorrentMembers(manifest.copy(files = listOf(good, good)), 7))
    }
}
